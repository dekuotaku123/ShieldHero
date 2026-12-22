// Offscreen document worker for the AI image blocker.
//
// Runs the bundled NSFW.js classifier (shared/ai-image-models.js) on the
// WebGL backend in a persistent DOM context. The service worker relays
// classify/ping requests here so inference is GPU-fast and the model loads
// once. Nothing is downloaded: the model ships in the package, and the only
// thing fetched is the picture being judged, which the page already loaded.
//
// Protocol (from background.js): { target: 'offscreen-ai', op, ... }
//   op:'classify'      { src, model } -> { success, scores, model } | { success:false, error }
//   op:'ping'          { model }      -> { ready:true, backend } | { ready:false, error }
//   op:'model_status'  { model }      -> { success, cached:true, bundled:true }
//   op:'clear_weights' { model }      -> { success, cleared:false }

const Models = self.AiImageModels;

// modelId -> { model, promise } so each model loads at most once.
const loaded = new Map();
let activeBackend = 'unknown';

async function ensureBackend() {
  // Offscreen documents have a real WebGL context (the service worker does
  // not), so prefer GPU; fall back to CPU only if WebGL init fails.
  try {
    await tf.setBackend('webgl');
  } catch (_) {
    try { await tf.setBackend('cpu'); } catch (_) {}
  }
  await tf.ready();
  activeBackend = (typeof tf.getBackend === 'function' && tf.getBackend()) || 'unknown';
  return activeBackend;
}

function loadModel(modelId) {
  const descriptor = Models.resolveModel(modelId);
  const id = descriptor.id;
  const entry = loaded.get(id);
  if (entry && entry.model) return Promise.resolve(entry.model);
  if (entry && entry.promise) return entry.promise;

  const promise = (async () => {
    await ensureBackend();
    // MobileNetV2 is a tfjs *layers* model; nsfwjs.load() handles it.
    const model = await nsfwjs.load(chrome.runtime.getURL(descriptor.modelPath));
    loaded.set(id, { model, promise: null });
    console.log('[ShieldHero] offscreen model ready:', id, 'backend:', activeBackend);
    return model;
  })().catch((err) => {
    // Drop the failed entry so a later ping retries.
    loaded.delete(id);
    console.error('[ShieldHero] offscreen model FAILED to load:', id, err);
    throw err;
  });

  loaded.set(id, { model: null, promise });
  return promise;
}

async function classify(src, modelId) {
  const descriptor = Models.resolveModel(modelId);
  const model = await loadModel(descriptor.id);

  // The page's own picture. force-cache reuses the image the page just
  // loaded, so this is usually free; no cookies are sent.
  const resp = await fetch(src, { credentials: 'omit', cache: 'force-cache' });
  if (!resp.ok) throw new Error('HTTP ' + resp.status);
  const blob = await resp.blob();

  let bitmap;
  const opts = Models.decodeOptions(descriptor);
  try {
    bitmap = opts ? await createImageBitmap(blob, opts) : await createImageBitmap(blob);
  } catch (_) {
    bitmap = await createImageBitmap(blob);
  }

  try {
    const predictions = await model.classify(bitmap);
    const scores = {};
    for (const p of predictions) scores[p.className] = p.probability;
    return { scores, model: descriptor.id };
  } finally {
    if (bitmap && typeof bitmap.close === 'function') bitmap.close();
  }
}

chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
  if (!message || message.target !== 'offscreen-ai') return; // not for us

  if (message.op === 'classify') {
    classify(message.src, message.model)
      .then((res) => sendResponse({ success: true, scores: res.scores, model: res.model }))
      .catch((err) => sendResponse({ success: false, error: err && err.message || String(err) }));
    return true; // async
  }

  if (message.op === 'ping') {
    loadModel(message.model)
      .then(() => sendResponse({ ready: true, backend: activeBackend }))
      .catch((err) => sendResponse({ ready: false, error: err && err.message || String(err) }));
    return true; // async
  }

  if (message.op === 'model_status') {
    const descriptor = Models.resolveModel(message.model);
    sendResponse({
      success: true,
      model: descriptor.id,
      cached: true,
      bundled: true,
      available: true,
      loaded: loaded.has(descriptor.id) && !!loaded.get(descriptor.id).model
    });
    return false;
  }

  if (message.op === 'clear_weights') {
    sendResponse({ success: true, cleared: false });
    return false;
  }

  return false;
});
