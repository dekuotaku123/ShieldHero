@echo off
rem ShieldHero extension tests (node only; no browser, no network).
rem Usage: tests\run-tests.cmd
pushd "%~dp0.."
"C:\Program Files\nodejs\node.exe" --test tests\shieldhero.test.js tests\background.test.js tests\engine.test.js tests\files.test.js tests\network-audit.test.js
set RC=%ERRORLEVEL%
popd
exit /b %RC%
