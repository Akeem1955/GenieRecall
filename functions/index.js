"use strict";

const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { onCall, HttpsError } = require("firebase-functions/v2/https");
const { defineSecret } = require("firebase-functions/params");

initializeApp();
const geminiKey = defineSecret("GENIE_GEMINI_API_KEY");
const languages = new Set(["en", "es", "fr", "pt", "ar", "de", "it", "hi", "ja", "ko", "zh"]);

exports.genieLiveToken = onCall({
  enforceAppCheck: true,
  secrets: [geminiKey],
  maxInstances: 2,
  timeoutSeconds: 20,
}, async (request) => {
  const { mode, language } = request.data || {};
  if (!["translate", "captions"].includes(mode) || !languages.has(language)) {
    throw new HttpsError("invalid-argument", "Choose a supported language and media mode.");
  }

  const database = getFirestore();
  const quota = database.collection("_genieLive").doc("tokenQuota");
  const minute = Math.floor(Date.now() / 60_000);
  await database.runTransaction(async (transaction) => {
    const current = (await transaction.get(quota)).data();
    const used = current?.minute === minute ? current.used : 0;
    if (used >= 15) throw new HttpsError("resource-exhausted", "The Live session quota is busy.");
    transaction.set(quota, { minute, used: used + 1 });
  });

  const translating = mode === "translate";
  const setup = {
    model: "models/" + (translating ? "gemini-3.5-live-translate-preview" : "gemini-3.5-transcribe-live"),
    inputAudioTranscription: translating ? {} : { languageCodes: [] },
    generationConfig: { responseModalities: [translating ? "AUDIO" : "TEXT"] },
  };
  if (translating) {
    setup.outputAudioTranscription = {};
    setup.generationConfig.translationConfig = { targetLanguageCode: language, echoTargetLanguage: false };
  }
  const now = Date.now();
  const response = await fetch("https://generativelanguage.googleapis.com/v1beta/auth_tokens", {
    method: "POST",
    headers: { "x-goog-api-key": geminiKey.value(), "content-type": "application/json" },
    signal: AbortSignal.timeout(9_000),
    body: JSON.stringify({
      uses: 1,
      newSessionExpireTime: new Date(now + 60_000).toISOString(),
      expireTime: new Date(now + 10 * 60_000).toISOString(),
      bidiGenerateContentSetup: setup,
    }),
  });
  if (!response.ok) throw new HttpsError("unavailable", "Gemini Live could not start.");
  const data = await response.json();
  if (typeof data.name !== "string" || !data.name) throw new HttpsError("unavailable", "Gemini Live returned no token.");
  return { token: data.name, setup };
});
