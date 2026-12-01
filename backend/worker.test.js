import test from "node:test";
import assert from "node:assert/strict";
import worker from "./worker.js";

function commandRequest(message = "hello") {
  return new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": Math.random().toString() },
    body: JSON.stringify({ message, history: [{ user: "Earlier question", assistant: "Earlier answer" }] })
  });
}

test("Gemini structured response is parsed and returned", async () => {
  let received;
  const env = {
    GEMINI_API_KEY: "test-key",
    AI: { async run() { throw new Error("Workers AI must not be used"); } },
    OPENAI_API_KEY: "must-not-be-used"
  };
  globalThis.fetch = async (url, options) => {
    received = { url: String(url), options, body: JSON.parse(options.body) };
    return new Response(JSON.stringify({
      candidates: [{ content: { parts: [{ text: JSON.stringify({
        reply: "Hello from Gemini-powered JARVIS.",
        action: { type: "", value: "", requires_confirmation: false }
      }) }] } }]
    }), { status: 200, headers: { "content-type": "application/json" } });
  };
  const response = await worker.fetch(commandRequest(), env);
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.reply, "Hello from Gemini-powered JARVIS.");
  assert.equal(data.action.type, "");
  assert.match(received.url, /gemini-3\\.1-flash-lite:generateContent/);
  assert.equal(received.options.headers["x-goog-api-key"], "test-key");
  assert.equal(received.body.generationConfig.responseMimeType, "application/json");
  assert.equal(received.body.contents.some(turn => turn.parts?.[0]?.text === "Earlier question"), true);
});

test("Gemini free-tier limit returns 429 and never falls back to another provider", async () => {
  let called = false;
  globalThis.fetch = async () => {
    called = true;
    return new Response(JSON.stringify({ error: { message: "quota exceeded" } }), { status: 429 });
  };
  const response = await worker.fetch(commandRequest("quota test"), {
    GEMINI_API_KEY: "test-key",
    AI: { async run() { throw new Error("must not run"); } },
    OPENAI_API_KEY: "must-not-be-used"
  });
  assert.equal(called, true);
  assert.equal(response.status, 429);
  assert.match((await response.json()).error, /will not switch to a paid provider/i);
});

test("missing Gemini key reports unconfigured without using legacy providers", async () => {
  const response = await worker.fetch(commandRequest("test missing provider"), {
    AI: { async run() { throw new Error("must not run"); } },
    OPENAI_API_KEY: "must-not-be-used"
  });
  assert.equal(response.status, 503);
  assert.match((await response.json()).error, /No other or paid AI provider will be used/);
});
