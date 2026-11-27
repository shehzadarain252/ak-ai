# AK AI backend — Gemini proxy

The AK AI Android app never contains a Gemini API key. It calls this
small server, and this server calls Gemini with the key from its
environment.

## Endpoints

| Method | Path | Description |
| ------ | ---- | ----------- |
| GET | `/health` | `{ status, aiConfigured, model }` — use it to test the URL from the app's Settings |
| POST | `/api/chat` | Body `{ message, history? }` → `{ answer }`. 400 = no message, 503 = no API key on the server |

## Run locally

```bash
cd backend
npm install
cp .env.example .env
# edit .env and paste your Gemini API key (Google AI Studio, free tier)
npm start
# server on http://localhost:3000
```

## Deploy free on Render

1. Push this project to GitHub.
2. Render dashboard → **New +** → **Web Service** → pick the repo.
3. Root Directory: `backend`
4. Build Command: `npm install`
5. Start Command: `node server.js`
6. Environment → add `GEMINI_API_KEY` (your key from Google AI Studio).
   Optional: `GEMINI_MODEL` (default `gemini-1.5-flash`).
7. Deploy. Render gives you a URL like
   `https://ak-ai-backend.onrender.com`.
8. In the AK AI app → Settings → Backend URL → paste that URL → **Test**.
   It should say "Backend reachable, Gemini AI is configured."

Notes:

- Render's free tier sleeps after inactivity: the first AI answer after
  a while can take 30–60 seconds while the service wakes up. That is
  normal; the app shows "Thinking…" meanwhile.
- The key is only ever in Render's environment variables (or your local
  `.env`, which is git-ignored). It is never in the APK or the repo.
- If the key is missing, `/api/chat` returns HTTP 503 and the app says
  so plainly instead of faking an answer.
