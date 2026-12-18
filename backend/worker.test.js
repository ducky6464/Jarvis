import test from "node:test";
import assert from "node:assert/strict";
import worker from "./worker.js";

let requestId = 0;
function request(message = "hello") {
  return new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": `test-${++requestId}` },
    body: JSON.stringify({ message, history: [{ user: "Earlier question", assistant: "Earlier answer" }] })
  });
}

test("Granite OpenAI-compatible chat response is returned with recent conversation context", async () => {
  let calledModel = "";
  let received;
  const env = { AI: { async run(model, input) {
    calledModel = model;
    received = input;
    return {
      choices: [{ message: { role: "assistant", content: "Hello from JARVIS." } }],
      usage: { neurons: 0.1 }
    };
  } } };
  const response = await worker.fetch(request(), env);
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.reply, "Hello from JARVIS.");
  assert.equal(data.provider, "Cloudflare Workers AI");
  assert.equal(calledModel, "@cf/ibm-granite/granite-4.0-h-micro");
  assert.equal(received.messages.some(turn => turn.content === "Earlier question"), true);
});

test("voice transcription defaults to English and supports requested Farsi", async () => {
  const wav = new Uint8Array(320);
  wav.set([82, 73, 70, 70, 1, 2, 3, 4], 0);
  const calls = [];
  const env = { AI: { async run(model, input) {
    calls.push({ model, input });
    return { text: input.language === "fa" ? "سلام، حال شما چطور است؟" : "Open YouTube and search for Minecraft." };
  } } };
  const english = await worker.fetch(new Request("https://jarvis.example/voice/transcribe", {
    method: "POST",
    headers: { "content-type": "audio/wav", "CF-Connecting-IP": "voice-en-" + (++requestId) },
    body: wav
  }), env);
  assert.equal(english.status, 200);
  assert.equal((await english.json()).language, "en");
  const farsi = await worker.fetch(new Request("https://jarvis.example/voice/transcribe", {
    method: "POST",
    headers: { "content-type": "audio/wav", "X-Jarvis-Language": "fa", "CF-Connecting-IP": "voice-fa-" + (++requestId) },
    body: wav
  }), env);
  assert.equal(farsi.status, 200);
  const farsiData = await farsi.json();
  assert.equal(farsiData.text, "سلام، حال شما چطور است؟");
  assert.equal(farsiData.language, "fa");
  assert.equal(calls.length, 2);
  assert.equal(calls[0].model, "@cf/openai/whisper-large-v3-turbo");
  assert.equal(calls[0].input.task, "transcribe");
  assert.equal(calls[0].input.language, "en");
  assert.equal(calls[1].input.language, "fa");
  assert.ok(calls.every(call => typeof call.input.audio === "string" && call.input.audio.length > 0));
});

test("unsupported voice language codes safely fall back to English", async () => {
  let detectedLanguage = "";
  const response = await worker.fetch(new Request("https://jarvis.example/voice/transcribe", {
    method: "POST",
    headers: { "content-type": "audio/wav", "X-Jarvis-Language": "unsupported!", "CF-Connecting-IP": "voice-invalid-" + (++requestId) },
    body: new Uint8Array(320)
  }), { AI: { async run(model, input) { detectedLanguage = input.language; return { text: "Test." }; } } });
  assert.equal(response.status, 200);
  assert.equal(detectedLanguage, "en");
});

test("voice transcription rejects non-WAV and oversized recordings before inference", async () => {
  let called = false;
  const env = { AI: { async run() { called = true; return { text: "unexpected" }; } } };
  const wrongType = await worker.fetch(new Request("https://jarvis.example/voice/transcribe", {
    method: "POST", headers: { "content-type": "text/plain" }, body: "hello"
  }), env);
  assert.equal(wrongType.status, 415);
  const oversized = await worker.fetch(new Request("https://jarvis.example/voice/transcribe", {
    method: "POST", headers: { "content-type": "audio/wav" }, body: new Uint8Array(1_500_001)
  }), env);
  assert.equal(oversized.status, 413);
  assert.equal(called, false);
});

test("legacy Workers AI response shape remains supported", async () => {
  const response = await worker.fetch(request("legacy"), {
    AI: { async run() { return { response: "Legacy reply." }; } }
  });
  assert.equal(response.status, 200);
  assert.equal((await response.json()).reply, "Legacy reply.");
});

test("daily quota errors return a clear no-paid-fallback message", async () => {
  const response = await worker.fetch(request("quota test"), {
    AI: { async run() { throw new Error("daily neuron quota exceeded"); } }
  });
  assert.equal(response.status, 429);
  assert.match((await response.json()).error, /No paid fallback is enabled/i);
});

test("empty messages are rejected before model inference", async () => {
  let called = false;
  const response = await worker.fetch(request(""), { AI: { async run() { called = true; return {}; } } });
  assert.equal(response.status, 400);
  assert.equal(called, false);
});

test("health endpoint identifies the active model without an API key", async () => {
  const response = await worker.fetch(new Request("https://jarvis.example/health"), {});
  const data = await response.json();
  assert.equal(data.status, "ok");
  assert.equal(data.provider, "cloudflare-workers-ai");
  assert.equal(data.model, "@cf/ibm-granite/granite-4.0-h-micro");
  assert.equal(data.visionModel, "@cf/moondream/moondream3.1-9B-A2B");
  assert.equal(data.visionFallbackModel, "@cf/qwen/qwen3.8-27b");
});

test("camera and gallery images use a concise Moondream visual query", async () => {
  const image = "data:image/jpeg;base64,ZmFrZQ==";
  let calledModel = "";
  let received;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST", headers: { "content-type": "application/json", "CF-Connecting-IP": "vision-" + (++requestId) },
    body: JSON.stringify({ message: "What phone is this?", image })
  }), { AI: { async run(model, input) {
    calledModel = model;
    received = input;
    return { answer: "It appears to be a Samsung Galaxy S25." };
  } } });
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.reply, "It appears to be a Samsung Galaxy S25.");
  assert.equal(data.model, "@cf/moondream/moondream3.1-9B-A2B");
  assert.equal(calledModel, "@cf/moondream/moondream3.1-9B-A2B");
  assert.equal(received.task, "query");
  assert.equal(received.image, image);
  assert.match(received.question, /Android is an operating system, not a phone brand/);
  assert.match(received.question, /one or two short sentences/);
  assert.equal(received.reasoning, false);
  assert.equal(received.max_tokens, 150);
});

test("vision falls back to Qwen if the fast vision model fails", async () => {
  const image = "data:image/jpeg;base64,ZmFrZQ==";
  const called = [];
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST", headers: { "content-type": "application/json", "CF-Connecting-IP": "vision-fallback-" + (++requestId) },
    body: JSON.stringify({ message: "What phone is this?", image })
  }), { AI: { async run(model, input) {
    called.push(model);
    if (model === "@cf/moondream/moondream3.1-9B-A2B") throw new Error("temporary model error");
    return { choices: [{ message: { content: "It appears to be a Samsung Galaxy S25." } }] };
  } } });
  assert.equal(response.status, 200);
  assert.equal((await response.json()).reply, "It appears to be a Samsung Galaxy S25.");
  assert.deepEqual(called, ["@cf/moondream/moondream3.1-9B-A2B", "@cf/qwen/qwen3.8-27b"]);
});

test("invalid image data is rejected before inference", async () => {
  let called = false;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST", headers: { "content-type": "application/json", "CF-Connecting-IP": "bad-image-" + (++requestId) },
    body: JSON.stringify({ message: "describe", image: "not-an-image" })
  }), { AI: { async run() { called = true; return {}; } } });
  assert.equal(response.status, 400);
  assert.equal(called, false);
});


test("document mode accepts bounded full text beyond the normal chat limit", async () => {
  const longText = "document ".repeat(1200);
  let received;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "document-" + (++requestId) },
    body: JSON.stringify({ message: longText, document: true })
  }), { AI: { async run(model, input) { received = input; return { response: "Document summary." }; } } });
  assert.equal(response.status, 200);
  assert.equal(received.messages.at(-1).content, longText.trim());
});

test("document mode rejects text beyond 24,000 characters before inference", async () => {
  let called = false;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "large-document-" + (++requestId) },
    body: JSON.stringify({ message: "x".repeat(24001), document: true })
  }), { AI: { async run() { called = true; return { response: "No" }; } } });
  assert.equal(response.status, 400);
  assert.equal(called, false);
});

test("advanced JARVIS modes receive a larger response budget", async () => {
  let received;
  const response = await worker.fetch(request("JARVIS_MULTI_AGENT: Plan a project"), {
    AI: { async run(model, input) { received = input; return { response: "Agent report." }; } }
  });
  assert.equal(response.status, 200);
  assert.equal(received.max_tokens, 1800);
});

test("wrapped vision model output is extracted correctly", async () => {
  const image = "data:image/jpeg;base64,ZmFrZQ==";
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST", headers: { "content-type": "application/json", "CF-Connecting-IP": "wrapped-vision-" + (++requestId) },
    body: JSON.stringify({ message: "Describe this image", image })
  }), { AI: { async run() { return { result: { answer: "A wrapped model answer." } }; } } });
  assert.equal(response.status, 200);
  assert.equal((await response.json()).reply, "A wrapped model answer.");
});

test("empty model output includes a diagnostic code and safe output-key details", async () => {
  const image = "data:image/jpeg;base64,ZmFrZQ==";
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST", headers: { "content-type": "application/json", "CF-Connecting-IP": "empty-vision-" + (++requestId) },
    body: JSON.stringify({ message: "Describe this image", image })
  }), { AI: { async run() { return { unexpected_field: true }; } } });
  assert.equal(response.status, 502);
  const data = await response.json();
  assert.equal(data.code, "AI_EMPTY_RESPONSE");
  assert.deepEqual(data.outputKeys, ["unexpected_field"]);
});

test("privacy-safe diagnostic reports are accepted without chat or image fields", async () => {
  const originalError = console.error;
  let logged = "";
  console.error = (...args) => { logged = args.join(" "); };
  try {
    const response = await worker.fetch(new Request("https://jarvis.example/report", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        feature: "Live Vision",
        errorType: "IllegalStateException",
        errorMessage: "AI_EMPTY_RESPONSE",
        suggestedFix: "Check Workers AI model output and daily allowance.",
        appVersion: "0.15.2",
        androidApi: 31
      })
    }), {});
    assert.equal(response.status, 200);
    const data = await response.json();
    assert.equal(data.ok, true);
    assert.ok(data.reportId);
    assert.match(logged, /JARVIS_DIAGNOSTIC_REPORT/);
    assert.doesNotMatch(logged, /conversation|imageData|clipboardContents/);
  } finally {
    console.error = originalError;
  }
});
