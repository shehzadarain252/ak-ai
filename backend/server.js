/**
 * AK AI backend — Gemini proxy for the AK AI Android app.
 *
 * The Android app NEVER talks to Google AI directly and NEVER contains
 * an API key. It calls POST /api/chat on this server, and this server
 * calls Gemini with the key from its environment.
 *
 * Endpoints:
 *   GET  /health    -> { status: "ok", aiConfigured: true/false }
 *   POST /api/chat  -> { message, history? } -> { answer }
 *                      400 when message is missing, 503 when no API key.
 *
 * Run locally:  npm install && cp .env.example .env (add your key) && npm start
 * Deploy free:  see backend/README.md (Render free tier).
 */
const express = require("express");
const cors = require("cors");
require("dotenv").config();
const { GoogleGenerativeAI } = require("@google/generative-ai");

const app = express();
app.use(cors());
app.use(express.json({ limit: "100kb" }));

const GEMINI_API_KEY = process.env.GEMINI_API_KEY || "";
const GEMINI_MODEL = process.env.GEMINI_MODEL || "gemini-1.5-flash";
const PORT = process.env.PORT || 3000;

let genAI = null;

function getModel() {
  if (!GEMINI_API_KEY) return null;
  if (!genAI) genAI = new GoogleGenerativeAI(GEMINI_API_KEY);
  return genAI.getGenerativeModel({ model: GEMINI_MODEL });
}

function aiConfigured() {
  return Boolean(GEMINI_API_KEY);
}

app.get("/health", (_req, res) => {
  res.json({
    status: "ok",
    aiConfigured: aiConfigured(),
    model: aiConfigured() ? GEMINI_MODEL : null,
  });
});

app.post("/api/chat", async (req, res) => {
  const { message, history } = req.body || {};
  if (!message || typeof message !== "string" || !message.trim()) {
    return res.status(400).json({ error: "message is required" });
  }
  const model = getModel();
  if (!model) {
    return res.status(503).json({
      error: "Gemini AI is not configured on this backend. Add GEMINI_API_KEY to the environment and restart the server.",
    });
  }
  try {
    const contents = [];
    if (Array.isArray(history)) {
      for (const item of history.slice(-10)) {
        if (!item || typeof item.text !== "string") continue;
        contents.push({
          role: item.role === "model" ? "model" : "user",
          parts: [{ text: item.text.slice(0, 2000) }],
        });
      }
    }
    contents.push({ role: "user", parts: [{ text: message.slice(0, 4000) }] });
    const result = await model.generateContent({ contents });
    const answer = (result.response.text() || "").trim();
    if (!answer) {
      return res.status(500).json({ error: "The AI returned an empty answer." });
    }
    res.json({ answer });
  } catch (error) {
    console.error("Gemini request failed:", error && error.message ? error.message : error);
    res.status(500).json({ error: "AI request failed. Please try again." });
  }
});

app.listen(PORT, () => {
  console.log(`AK AI backend listening on port ${PORT}`);
  console.log(`Gemini AI configured: ${aiConfigured() ? "yes" : "NO — set GEMINI_API_KEY in the environment"}`);
  if (aiConfigured()) console.log(`Gemini model: ${GEMINI_MODEL}`);
});
