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
  assert.equal(data.visionModel, "@cf/qwen/qwen3.8-27b");
});

test("camera and gallery images use Qwen multimodal chat input", async () => {
  const image = "data:image/jpeg;base64,ZmFrZQ==";
  let calledModel = "";
  let received;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST", headers: { "content-type": "application/json", "CF-Connecting-IP": "vision-" + (++requestId) },
    body: JSON.stringify({ message: "What is in this picture?", image })
  }), { AI: { async run(model, input) {
    calledModel = model;
    received = input;
    return { answer: "It is a test image.", metrics: { inputTokens: 1 } };
  } } });
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.reply, "It is a test image.");
  assert.equal(data.model, "@cf/qwen/qwen3.8-27b");
  assert.equal(calledModel, "@cf/qwen/qwen3.8-27b");
  assert.equal(received.messages.at(-1).content[0].text.includes("What is in this picture?"), true);
  assert.deepEqual(received.messages.at(-1).content[1], { type: "image_url", image_url: { url: image } });
  assert.equal(received.reasoning_effort, "low");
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
