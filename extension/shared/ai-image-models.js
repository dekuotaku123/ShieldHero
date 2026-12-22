// Registry of the image classifiers the AI image blocker can run.
//
// One descriptor per model, shared by every context that touches
// classification: the content script (thresholds + cache tagging), the
// offscreen document and service worker (loading + inference), and the tests.
//
// ShieldHero ships one model, bundled in the package, so nothing is ever
// downloaded:
//
//   nsfwjs  MobileNetV2, a tfjs *layers* model loaded through nsfwjs. Five
//           classes (Porn/Hentai/Sexy/Drawing/Neutral). 2.6 MB, offline.
//
// (BlockNSFW also offered vit384 and n017, whose weights it downloaded from
// the network on first use; they are not part of ShieldHero.)
(function (root) {
  'use strict';

  var MODELS = {
    nsfwjs: {
      id: 'nsfwjs',
      label: 'NSFW.js (MobileNetV2)',
      blurb: 'Bundled and offline. Five categories.',
      kind: 'nsfwjs-layers',
      inputSize: 224,
      bundled: true,
      // Directory, not a file: nsfwjs.load() appends model.json itself.
      modelPath: 'nsfwjs/',
      // Score keys this model produces, used to identify cached scores.
      scoreKeys: ['Porn', 'Hentai', 'Sexy', 'Drawing', 'Neutral'],
      thresholds: {
        relaxed: { pornHentai: 0.80, sexy: 0.97 },
        balanced: { pornHentai: 0.60, sexy: 0.90 },
        strict: { pornHentai: 0.45, sexy: 0.80 }
      }
    }
  };

  // The model everyone runs, and the one that judges pictures when anything
  // else is asked for. Both the bundled model.
  var DEFAULT_MODEL_ID = 'nsfwjs';
  var FALLBACK_MODEL_ID = 'nsfwjs';
  var DEFAULT_STRICTNESS = 'balanced';

  function getModel(id) {
    var key = String(id || '').trim();
    return Object.prototype.hasOwnProperty.call(MODELS, key) ? MODELS[key] : null;
  }

  // Never throws and never returns null: an unknown/absent id means the
  // default. If the default can't run yet, the classifier hands the picture to
  // the bundled fallback, so a corrupt setting still degrades to a working
  // model rather than to no filtering at all.
  function resolveModel(id) {
    return getModel(id) || MODELS[DEFAULT_MODEL_ID];
  }

  function fallbackModel() {
    return MODELS[FALLBACK_MODEL_ID];
  }

  function normalizeModelId(id) {
    return resolveModel(id).id;
  }

  function normalizeStrictness(level) {
    var key = String(level || '').trim().toLowerCase();
    if (key === 'relaxed' || key === 'balanced' || key === 'strict') return key;
    return DEFAULT_STRICTNESS;
  }

  // Threshold preset for a (model, strictness) pair. The returned object also
  // carries `model`, so verdictFor() can tell which score shape the caller
  // meant even when the thresholds are passed around on their own.
  function getThresholds(modelId, level) {
    var model = resolveModel(modelId);
    var preset = model.thresholds[normalizeStrictness(level)];
    var out = { model: model.id };
    for (var k in preset) {
      if (Object.prototype.hasOwnProperty.call(preset, k)) out[k] = preset[k];
    }
    return out;
  }

  // True when a score object was produced by `modelId`. Used to reject cached
  // scores after a model switch: a 0.8 from MobileNet's Sexy class and a 0.8
  // NSFW probability from the ViT are not the same number, and re-deriving a
  // verdict from the wrong one silently blocks or unblocks the wrong images.
  function scoresMatchModel(scores, modelId) {
    if (!scores || typeof scores !== 'object') return false;
    var model = resolveModel(modelId);
    for (var i = 0; i < model.scoreKeys.length; i++) {
      if (Object.prototype.hasOwnProperty.call(scores, model.scoreKeys[i])) return true;
    }
    return false;
  }

  // No model's weights come from the network.
  function weightShardUrl() {
    return null;
  }

  // Graph models (vit384, n017) are loaded and run by shared/vit-classifier.js;
  // the bundled layers model goes through nsfwjs. Every inference route asks
  // this rather than comparing `kind` strings itself.
  function isGraphModel(modelId) {
    var model = typeof modelId === 'object' && modelId ? modelId : resolveModel(modelId);
    return String(model.kind || '').indexOf('tfjs-graph') === 0;
  }

  // createImageBitmap options for decoding an image for this model. Models fed
  // a plain squash can have the decoder resize straight to the input size,
  // which is cheap. A letterboxed model must keep the aspect ratio until the
  // padding is drawn, so it gets null: decode as-is, and the classifier scales
  // it into the padded square itself.
  function decodeOptions(modelId) {
    var model = typeof modelId === 'object' && modelId ? modelId : resolveModel(modelId);
    if (model.resize === 'letterbox') return null;
    return {
      resizeWidth: model.inputSize,
      resizeHeight: model.inputSize,
      resizeQuality: 'high'
    };
  }

  var exported = {
    MODELS: MODELS,
    DEFAULT_MODEL_ID: DEFAULT_MODEL_ID,
    FALLBACK_MODEL_ID: FALLBACK_MODEL_ID,
    DEFAULT_STRICTNESS: DEFAULT_STRICTNESS,
    getModel: getModel,
    resolveModel: resolveModel,
    fallbackModel: fallbackModel,
    normalizeModelId: normalizeModelId,
    normalizeStrictness: normalizeStrictness,
    getThresholds: getThresholds,
    scoresMatchModel: scoresMatchModel,
    weightShardUrl: weightShardUrl,
    isGraphModel: isGraphModel,
    decodeOptions: decodeOptions
  };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = exported;
  } else if (root) {
    root.AiImageModels = exported;
  }
})(typeof self !== 'undefined' ? self : (typeof globalThis !== 'undefined' ? globalThis : this));
