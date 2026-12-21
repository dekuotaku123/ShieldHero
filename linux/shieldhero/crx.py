"""Packs the ShieldHero browser extension into a signed CRX3 file (stdlib + the openssl CLI).

Chromium browsers on Linux accept force-installed extensions from any update URL listed in the
ExtensionInstallForcelist policy ("<id>;<update url>"). The update URL serves update_manifest()
XML that points at the .crx built by pack().

API:
  ensure_key(key_path)                 create a 2048-bit RSA key (PEM, mode 600) if missing
  extension_id(key_path) -> str        Chromium extension ID for that key
  pack(ext_dir, key_path, out_crx)     -> (ext_id, version)
  update_manifest(ext_id, version, crx_url) -> str   gupdate XML
  source_hash(ext_dir) -> str          sha256 of the extension source (repack only on change)
"""
import hashlib
import io
import json
import os
import shutil
import struct
import subprocess
import tempfile
import zipfile
from xml.sax.saxutils import quoteattr

CRX_MAGIC = b"Cr24"
CRX_VERSION = 3
SIGNATURE_CONTEXT = b"CRX3 SignedData\x00"
ZIP_DATE = (1980, 1, 1, 0, 0, 0)


class CrxError(Exception):
    pass


class OpensslMissing(CrxError):
    pass


def _openssl():
    exe = shutil.which("openssl")
    if not exe:
        raise OpensslMissing("openssl was not found on PATH; it is needed to sign the browser extension "
                             "(install the 'openssl' package)")
    return exe


def _run(args, data=None):
    try:
        p = subprocess.run([_openssl()] + args, input=data, stdout=subprocess.PIPE,
                           stderr=subprocess.PIPE, check=False)
    except OSError as e:
        raise OpensslMissing("could not run openssl: %s" % e)
    if p.returncode != 0:
        raise CrxError("openssl %s failed: %s" % (args[0], p.stderr.decode("utf-8", "replace").strip()))
    return p.stdout


def _write_atomic(path, data, mode=0o644):
    d = os.path.dirname(os.path.abspath(path))
    os.makedirs(d, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix=".tmp-", dir=d)
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        os.chmod(tmp, mode)
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


# ---- key and ID -------------------------------------------------------------------------------

def ensure_key(key_path):
    """Create a 2048-bit RSA private key (PEM, PKCS#8) at key_path if it does not exist."""
    if os.path.exists(key_path) and os.path.getsize(key_path) > 0:
        return
    pem = _run(["genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048"])
    if b"PRIVATE KEY" not in pem:
        raise CrxError("openssl genpkey returned no key")
    _write_atomic(key_path, pem, 0o600)


def public_key_der(key_path):
    """SubjectPublicKeyInfo DER of the key's public half."""
    if not os.path.exists(key_path):
        raise CrxError("extension key not found: %s" % key_path)
    return _run(["pkey", "-in", key_path, "-pubout", "-outform", "DER"])


def _id_from_der(der):
    digest = hashlib.sha256(der).hexdigest()[:32]
    return "".join(chr(ord("a") + int(c, 16)) for c in digest)


def extension_id(key_path):
    return _id_from_der(public_key_der(key_path))


# ---- zip and hash -----------------------------------------------------------------------------

def _files(ext_dir):
    """Sorted relative paths (forward slashes) of the extension's files, hidden files skipped."""
    out = []
    for root, dirs, files in os.walk(ext_dir):
        dirs[:] = sorted(d for d in dirs if not d.startswith(".") and d != "__pycache__")
        for name in files:
            if name.startswith("."):
                continue
            full = os.path.join(root, name)
            out.append(os.path.relpath(full, ext_dir).replace(os.sep, "/"))
    return sorted(out)


def source_hash(ext_dir):
    h = hashlib.sha256()
    for rel in _files(ext_dir):
        with open(os.path.join(ext_dir, rel), "rb") as f:
            data = f.read()
        name = rel.encode("utf-8")
        h.update(struct.pack("<I", len(name)) + name + struct.pack("<Q", len(data)))
        h.update(data)
    return h.hexdigest()


def _zip(ext_dir):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for rel in _files(ext_dir):
            info = zipfile.ZipInfo(rel, ZIP_DATE)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            with open(os.path.join(ext_dir, rel), "rb") as f:
                z.writestr(info, f.read())
    return buf.getvalue()


def manifest_version(ext_dir):
    with open(os.path.join(ext_dir, "manifest.json"), encoding="utf-8") as f:
        m = json.load(f)
    v = m.get("version")
    if not isinstance(v, str) or not v:
        raise CrxError("manifest.json has no version")
    return v


# ---- protobuf (just enough for CrxFileHeader) -------------------------------------------------

def _varint(n):
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def _field_bytes(field, data):
    return _varint((field << 3) | 2) + _varint(len(data)) + data


# ---- CRX3 -------------------------------------------------------------------------------------

def pack(ext_dir, key_path, out_crx):
    """Zip ext_dir, sign it as CRX3 and write out_crx atomically. Returns (ext_id, version)."""
    if not os.path.isfile(os.path.join(ext_dir, "manifest.json")):
        raise CrxError("no manifest.json in %s" % ext_dir)
    version = manifest_version(ext_dir)
    der = public_key_der(key_path)
    crx_id = hashlib.sha256(der).digest()[:16]
    signed_header_data = _field_bytes(1, crx_id)                  # SignedData { bytes crx_id = 1; }
    archive = _zip(ext_dir)
    to_sign = SIGNATURE_CONTEXT + struct.pack("<I", len(signed_header_data)) + signed_header_data + archive
    signature = _run(["dgst", "-sha256", "-sign", key_path], to_sign)
    proof = _field_bytes(1, der) + _field_bytes(2, signature)     # AsymmetricKeyProof
    header = _field_bytes(2, proof) + _field_bytes(10000, signed_header_data)  # CrxFileHeader
    data = CRX_MAGIC + struct.pack("<II", CRX_VERSION, len(header)) + header + archive
    _write_atomic(out_crx, data, 0o644)
    return _id_from_der(der), version


def update_manifest(ext_id, version, crx_url):
    """Omaha 'gupdate' XML that Chromium fetches from a force-install update URL."""
    return ("<?xml version='1.0' encoding='UTF-8'?>\n"
            "<gupdate xmlns='http://www.google.com/update2/response' protocol='2.0'>\n"
            "  <app appid=%s>\n"
            "    <updatecheck codebase=%s version=%s />\n"
            "  </app>\n"
            "</gupdate>\n") % (quoteattr(ext_id), quoteattr(crx_url), quoteattr(version))
