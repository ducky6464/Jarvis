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
function xkiroEnv(reply = "Hello from JARVIS.", inspect = () => {}) {
  return {
    XKIRO_API_KEY: "test-secret",
    XKIRO_FETCH: async (url, init) => {
      inspect(String(url), init);
      return new Response(JSON.stringify({
        choices: [{ message: { role: "assistant", content: reply } }],
        usage: { prompt_tokens: 10, completion_tokens: 5 }
      }), { status: 200, headers: { "content-type": "application/json" } });
    }
  };
}

test("chat requests use the free xKiro Qwen model and preserve recent context", async () => {
  let received;
  const response = await worker.fetch(request(), xkiroEnv("Hello from JARVIS.", (url, init) => {
    assert.equal(url, "https://api.xkiro.com/v1/chat/completions");
    assert.equal(init.method, "POST");
    assert.equal(init.headers.authorization, "Bearer test-secret");
    received = JSON.parse(init.body);
  }));
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.reply, "Hello from JARVIS.");
  assert.equal(data.provider, "xKiro");
  assert.equal(data.model, "qwen/qwen3.8-max:free");
  assert.equal(received.model, "qwen/qwen3.8-max:free");
  assert.equal(received.messages.some(turn => turn.content === "Earlier question"), true);
  assert.equal(received.max_tokens, 700);
});

test("vision requests send the image and short-answer instructions to xKiro", async () => {
  const image = "data:image/jpeg;base64,ZmFrZQ==";
  let received;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "vision-" + (++requestId) },
    body: JSON.stringify({ message: "What phone is this?", image })
  }), xkiroEnv("It appears to be a Samsung Galaxy S25.", (url, init) => {
    received = JSON.parse(init.body);
  }));
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.reply, "It appears to be a Samsung Galaxy S25.");
  assert.equal(data.provider, "xKiro");
  assert.equal(data.model, "qwen/qwen3.8-omni-flash:free");
  const userMessage = received.messages.at(-1);
  assert.equal(userMessage.content[0].type, "image_url");
  assert.equal(userMessage.content[0].image_url.url, image);
  assert.equal(userMessage.content[1].type, "text");
  assert.match(userMessage.content[1].text, /one or two short sentences/);
  assert.match(userMessage.content[1].text, /Android is an operating system/);
  const tools = received.tools.map(tool => tool.function.name);
  assert.ok(tools.includes("edit_image"));
  assert.ok(tools.includes("generate_image"));
  assert.equal(received.tool_choice, "auto");
});

test("missing xKiro secret fails clearly without calling the API", async () => {
  let called = false;
  const response = await worker.fetch(request(), {
    XKIRO_FETCH: async () => { called = true; throw new Error("should not run"); }
  });
  assert.equal(response.status, 503);
  assert.equal((await response.json()).code, "XKIRO_KEY_MISSING");
  assert.equal(called, false);
});

test("free model allowance errors never fall back to a paid model", async () => {
  const response = await worker.fetch(request("quota test"), {
    XKIRO_API_KEY: "test-secret",
    XKIRO_FETCH: async () => new Response(JSON.stringify({
      error: { message: "free model allowance reached" }
    }), { status: 429, headers: { "content-type": "application/json" } })
  });
  assert.equal(response.status, 429);
  assert.match((await response.json()).error, /No paid-model fallback is enabled/i);
});

test("xKiro speech output returns MP3 audio and keeps the API key server-side", async () => {
  const expectedAudio = new Uint8Array([73, 68, 51, 4, 5, 6, 7, 8]);
  let receivedUrl = "";
  let receivedHeaders;
  let receivedPayload;
  const response = await worker.fetch(new Request("https://jarvis.example/voice/speak", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "tts-basic-" + (++requestId) },
    body: JSON.stringify({ text: "Hello from JARVIS.", speed: 0.92 })
  }), {
    XKIRO_API_KEY: "private-test-key",
    XKIRO_FETCH: async (url, init) => {
      receivedUrl = String(url);
      receivedHeaders = init.headers;
      receivedPayload = JSON.parse(init.body);
      return new Response(expectedAudio, { status: 200, headers: { "content-type": "audio/mpeg" } });
    }
  });
  assert.equal(response.status, 200);
  assert.equal(receivedUrl, "https://api.xkiro.com/v1/audio/speech");
  assert.equal(receivedHeaders.authorization, "Bearer private-test-key");
  assert.equal(receivedPayload.model, "xkiro-voice");
  assert.equal(receivedPayload.input, "Hello from JARVIS.");
  assert.equal(receivedPayload.response_format, "mp3");
  assert.equal(receivedPayload.speed, undefined);
  assert.equal(response.headers.get("content-type"), "audio/mpeg");
  assert.equal(response.headers.get("x-jarvis-voice-provider"), "xKiro");
  assert.equal(response.headers.get("x-jarvis-voice-model"), "xkiro-voice");
  assert.deepEqual(new Uint8Array(await response.arrayBuffer()), expectedAudio);
  assert.equal(response.headers.get("authorization"), null);
});

test("xKiro speech output rejects empty and oversized input before inference", async () => {
  let called = false;
  const env = {
    XKIRO_API_KEY: "private-test-key",
    XKIRO_FETCH: async () => {
      called = true;
      return new Response(new Uint8Array([1]), { headers: { "content-type": "audio/mpeg" } });
    }
  };
  const empty = await worker.fetch(new Request("https://jarvis.example/voice/speak", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ text: "   " })
  }), env);
  assert.equal(empty.status, 400);
  assert.equal((await empty.json()).code, "TTS_TEXT_EMPTY");
  const oversized = await worker.fetch(new Request("https://jarvis.example/voice/speak", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ text: "x".repeat(2501) })
  }), env);
  assert.equal(oversized.status, 413);
  assert.equal((await oversized.json()).code, "TTS_TEXT_TOO_LARGE");
  assert.equal(called, false);
});

test("xKiro speech quota errors do not try a paid model", async () => {
  const requestedModels = [];
  const response = await worker.fetch(new Request("https://jarvis.example/voice/speak", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "tts-quota-" + (++requestId) },
    body: JSON.stringify({ text: "Small free test." })
  }), {
    XKIRO_API_KEY: "private-test-key",
    XKIRO_FETCH: async (url, init) => {
      requestedModels.push(JSON.parse(init.body).model);
      return new Response(JSON.stringify({ error: { message: "daily free quota exceeded" } }), {
        status: 429,
        headers: { "content-type": "application/json" }
      });
    }
  });
  assert.equal(response.status, 429);
  assert.equal((await response.json()).code, "TTS_FREE_QUOTA_EXHAUSTED");
  assert.deepEqual(requestedModels, ["xkiro-voice"]);
});

test("voice transcription still supports English and Farsi through the existing Whisper route", async () => {
  const wav = new Uint8Array(320);
  wav.set([82, 73, 70, 70, 1, 2, 3, 4], 0);
  const calls = [];
  const env = { AI: { async run(model, input) {
    calls.push({ model, input });
    return { text: input.language === "fa" ? "سلام، حال شما چطور است؟" : "Open YouTube and search for Minecraft." };
  } } };
  const english = await worker.fetch(new Request("https://jarvis.example/voice/transcribe", {
    method: "POST",
    headers: { "content-type": "audio/wav", "X-Jarvis-Language": "en", "CF-Connecting-IP": "voice-en-" + (++requestId) },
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
});

test("voice transcription omits the language hint for automatic multilingual detection", async () => {
  let receivedInput;
  const response = await worker.fetch(new Request("https://jarvis.example/voice/transcribe", {
    method: "POST",
    headers: { "content-type": "audio/wav", "CF-Connecting-IP": "voice-auto-" + (++requestId) },
    body: new Uint8Array(320)
  }), { AI: { async run(model, input) { receivedInput = input; return { text: "Bonjour, comment allez-vous ?" }; } } });
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.text, "Bonjour, comment allez-vous ?");
  assert.equal(data.autoDetected, true);
  assert.equal(data.language, null);
  assert.equal(receivedInput.task, "transcribe");
  assert.equal(Object.hasOwn(receivedInput, "language"), false);
  assert.match(receivedInput.initial_prompt, /original language actually spoken/i);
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

test("health reports xKiro and whether its secret is configured without exposing it", async () => {
  const response = await worker.fetch(new Request("https://jarvis.example/health"), {
    XKIRO_API_KEY: "test-secret",
    AI: { async run() {} }
  });
  const data = await response.json();
  assert.equal(data.status, "ok");
  assert.equal(data.provider, "xKiro");
  assert.equal(data.model, "qwen/qwen3.8-omni-flash:free");
  assert.equal(data.visionModel, "qwen/qwen3.8-omni-flash:free");
  assert.equal(data.xKiroConfigured, true);
  assert.equal(data.workersAiConfigured, true);
  assert.equal(data.diagnosticsStorageConfigured, false);
  assert.equal(data.version, "0.30.0");
  assert.equal(data.complexTaskModel, "qwen/qwen3.8-max:free");
  assert.equal(data.toolCallingModel, "qwen/qwen3.8-max:free");
  assert.equal(data.voiceTranscriptionProvider, "cloudflare-workers-ai");
  assert.equal(data.voiceOutputProvider, "xKiro");
  assert.equal(data.voiceOutputModel, "xkiro-voice");
  assert.equal(data.voiceTranscriptionModel, "@cf/openai/whisper-large-v3-turbo");
  assert.equal(data.imageGenerationProvider, "cloudflare-workers-ai");
  assert.equal(data.imageGenerationModel, "@cf/black-forest-labs/flux-1-schnell");
  assert.equal(data.imageEditingProvider, "cloudflare-workers-ai");
  assert.equal(data.imageEditingModel, "@cf/black-forest-labs/flux-2-klein-4b");
});

test("invalid image data is rejected before calling xKiro", async () => {
  let called = false;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST", headers: { "content-type": "application/json", "CF-Connecting-IP": "bad-image-" + (++requestId) },
    body: JSON.stringify({ message: "describe", image: "not-an-image" })
  }), { XKIRO_API_KEY: "test-secret", XKIRO_FETCH: async () => { called = true; } });
  assert.equal(response.status, 400);
  assert.equal(called, false);
});

test("document mode keeps the existing larger text allowance", async () => {
  const longText = "document ".repeat(1200);
  let received;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "document-" + (++requestId) },
    body: JSON.stringify({ message: longText, document: true })
  }), xkiroEnv("Document summary.", (url, init) => { received = JSON.parse(init.body); }));
  assert.equal(response.status, 200);
  assert.equal(received.messages.at(-1).content, longText.trim());
});

test("document mode rejects text beyond 24,000 characters before inference", async () => {
  let called = false;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "large-document-" + (++requestId) },
    body: JSON.stringify({ message: "x".repeat(24001), document: true })
  }), xkiroEnv("No", () => { called = true; }));
  assert.equal(response.status, 400);
  assert.equal(called, false);
});

test("advanced JARVIS modes keep their larger response budget", async () => {
  let received;
  const response = await worker.fetch(request("JARVIS_MULTI_AGENT: Plan a project"), xkiroEnv("Agent report.", (url, init) => {
    received = JSON.parse(init.body);
  }));
  assert.equal(response.status, 200);
  assert.equal(received.max_tokens, 1800);
});

test("empty model output is rejected with a diagnostic code", async () => {
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST", headers: { "content-type": "application/json", "CF-Connecting-IP": "empty-" + (++requestId) },
    body: JSON.stringify({ message: "hello" })
  }), {
    XKIRO_API_KEY: "test-secret",
    XKIRO_FETCH: async () => new Response(JSON.stringify({ unexpected_field: true }), {
      status: 200, headers: { "content-type": "application/json" }
    })
  });
  assert.equal(response.status, 502);
  assert.equal((await response.json()).code, "AI_EMPTY_RESPONSE");
});

function fakeDiagnosticsDb(options = {}) {
  const calls = [];
  return {
    calls,
    prepare(sql) {
      return {
        bind(...params) {
          return {
            async run() {
              calls.push({ sql, params });
              if (options.failInsert && sql.includes("INSERT INTO diagnostic_reports")) {
                throw new Error("simulated D1 write failure");
              }
              return { success: true };
            }
          };
        }
      };
    }
  };
}

const diagnosticBody = {
  eventId: "event-123456789",
  installationId: "01234567-89ab-cdef-0123-456789abcdef",
  feature: "Live Vision",
  stage: "visual_analysis",
  errorType: "IllegalStateException",
  errorCode: "AI_EMPTY_RESPONSE",
  errorMessage: "AI_EMPTY_RESPONSE token=do-not-log-this",
  suggestedFix: "Check the xKiro model response.",
  appVersion: "0.30.0",
  androidApi: 31,
  deviceModel: "Test Device"
};

test("diagnostic reports are stored in D1 and secrets are scrubbed", async () => {
  const db = fakeDiagnosticsDb();
  const response = await worker.fetch(new Request("https://jarvis.example/report", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(diagnosticBody)
  }), { DIAGNOSTICS_DB: db });

  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.ok, true);
  assert.equal(data.stored, true);
  assert.ok(data.reportId);
  assert.ok(data.receivedAt);
  assert.equal(db.calls.length, 3);
  assert.match(db.calls[0].sql, /INSERT INTO diagnostic_reports/);
  assert.equal(db.calls[0].params[0], data.reportId);
  assert.equal(db.calls[0].params[2], diagnosticBody.installationId);
  assert.equal(db.calls[0].params[3], "Live Vision");
  assert.match(db.calls[0].params[7], /token=\[redacted\]/);
  assert.doesNotMatch(JSON.stringify(db.calls), /do-not-log-this/);
});

test("diagnostics never claim success when durable storage is missing", async () => {
  const response = await worker.fetch(new Request("https://jarvis.example/report", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(diagnosticBody)
  }), {});
  assert.equal(response.status, 503);
  assert.equal((await response.json()).code, "DIAGNOSTICS_STORAGE_UNAVAILABLE");
});

test("diagnostics report storage failures instead of false success", async () => {
  const db = fakeDiagnosticsDb({ failInsert: true });
  const response = await worker.fetch(new Request("https://jarvis.example/report", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(diagnosticBody)
  }), { DIAGNOSTICS_DB: db });
  assert.equal(response.status, 503);
  assert.equal((await response.json()).code, "DIAGNOSTIC_STORAGE_FAILED");
});

test("diagnostic reports are rate-limited per client", async () => {
  const db = fakeDiagnosticsDb();
  const headers = { "content-type": "application/json", "CF-Connecting-IP": "diagnostic-limit-" + (++requestId) };
  const body = JSON.stringify({
    ...diagnosticBody,
    feature: "Voice",
    errorType: "IllegalStateException",
    errorMessage: "VOICE_EMPTY_TRANSCRIPT",
    suggestedFix: "Retry voice transcription."
  });
  let last;
  for (let index = 0; index < 11; index += 1) {
    last = await worker.fetch(new Request("https://jarvis.example/report", {
      method: "POST",
      headers,
      body
    }), { DIAGNOSTICS_DB: db });
  }
  assert.equal(last.status, 429);
  assert.equal((await last.json()).code, "DIAGNOSTIC_RATE_LIMITED");
});

test("voice mode uses a shorter answer budget", async () => {
  let received;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "voice-mode-" + (++requestId) },
    body: JSON.stringify({ message: "Explain gravity.", responseMode: "voice" })
  }), xkiroEnv("Gravity pulls objects toward each other.", (url, init) => {
    received = JSON.parse(init.body);
  }));
  assert.equal(response.status, 200);
  assert.equal(received.max_tokens, 180);
  assert.equal(received.reasoning_effort, "none");
  assert.equal(received.temperature, undefined);
  assert.equal(received.top_p, undefined);
  assert.match(received.messages[0].content, /You are JARVIS, a voice assistant/);
  assert.match(received.messages[0].content, /under-18 user/);
  assert.match(received.messages[0].content, /easy to speak aloud/);
});

test("complex code and reasoning requests use the free Qwen Max model", async () => {
  let received;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "reasoning-route-" + (++requestId) },
    body: JSON.stringify({ message: "JARVIS_CODE_DEBUGGER: Review this small Kotlin function." })
  }), xkiroEnv("The function has one issue.", (url, init) => {
    received = JSON.parse(init.body);
  }));
  assert.equal(response.status, 200);
  assert.equal(received.model, "qwen/qwen3.8-max:free");
  assert.equal(received.reasoning_effort, "none");
  assert.equal(received.temperature, undefined);
  assert.equal(received.top_p, undefined);
  assert.equal((await response.json()).model, "qwen/qwen3.8-max:free");
});

test("translation mode requires translation-only output", async () => {
  let received;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "translation-mode-" + (++requestId) },
    body: JSON.stringify({ message: "Translate the phrase 'your name' into Farsi.", responseMode: "translation" })
  }), xkiroEnv("اسم شما", (url, init) => {
    received = JSON.parse(init.body);
  }));
  assert.equal(response.status, 200);
  assert.equal(received.max_tokens, 160);
  assert.equal(received.temperature, 0.1);
  assert.equal(received.top_p, undefined);
  assert.equal(received.messages.length, 2);
  assert.match(received.messages[0].content, /precise translation engine/i);
  assert.match(received.messages[0].content, /Return only the translation/);
});

test("long translation requests receive a larger output budget without exceeding the cap", async () => {
  let received;
  const longMessage = "Translate this Farsi transcript into English: " + "سلام، من امروز به مکتب می‌روم. ".repeat(90);
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "translation-long-" + (++requestId) },
    body: JSON.stringify({ message: longMessage, responseMode: "translation" })
  }), xkiroEnv("I am going to school today.", (url, init) => {
    received = JSON.parse(init.body);
  }));
  assert.equal(response.status, 200);
  assert.ok(received.max_tokens > 160);
  assert.ok(received.max_tokens <= 1400);
  assert.equal(received.temperature, 0.1);
  assert.equal(received.top_p, undefined);
});

test("image generation uses the Cloudflare Flux model and returns JPEG bytes", async () => {
  let receivedModel = "";
  let receivedInput;
  const expectedBytes = new TextEncoder().encode("A".repeat(4096));
  const encoded = btoa("A".repeat(4096));
  const response = await worker.fetch(new Request("https://jarvis.example/image/generate", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "image-" + (++requestId) },
    body: JSON.stringify({ prompt: "A blue moon over a quiet futuristic city." })
  }), {
    AI: {
      async run(model, input) {
        receivedModel = model;
        receivedInput = input;
        return { image: encoded };
      }
    }
  });
  assert.equal(response.status, 200);
  assert.equal(receivedModel, "@cf/black-forest-labs/flux-1-schnell");
  assert.equal(receivedInput.prompt, "A blue moon over a quiet futuristic city.");
  assert.equal(receivedInput.steps, 4);
  assert.equal(response.headers.get("content-type"), "image/jpeg");
  assert.deepEqual(new Uint8Array(await response.arrayBuffer()), expectedBytes);
});

test("image generation rejects restricted prompts before model inference", async () => {
  let called = false;
  const response = await worker.fetch(new Request("https://jarvis.example/image/generate", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "image-safe-" + (++requestId) },
    body: JSON.stringify({ prompt: "graphic violence scene" })
  }), {
    AI: { async run() { called = true; return { image: btoa("bad") }; } }
  });
  assert.equal(response.status, 400);
  assert.equal(called, false);
});

test("image generation reports free allowance exhaustion without trying another model", async () => {
  const models = [];
  const response = await worker.fetch(new Request("https://jarvis.example/image/generate", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "image-quota-" + (++requestId) },
    body: JSON.stringify({ prompt: "A glass greenhouse in a forest." })
  }), {
    AI: {
      async run(model) {
        models.push(model);
        throw new Error("Daily neuron quota limit reached");
      }
    }
  });
  assert.equal(response.status, 429);
  assert.equal(models.length, 1);
  assert.equal(models[0], "@cf/black-forest-labs/flux-1-schnell");
  const data = await response.json();
  assert.equal(data.code, "IMAGE_FREE_QUOTA_EXHAUSTED");
  assert.ok(data.diagnosticId);
  assert.match(data.error, /will not switch to a paid image model/i);
});

test("image generation rejects missing prompts", async () => {
  let called = false;
  const response = await worker.fetch(new Request("https://jarvis.example/image/generate", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "image-empty-" + (++requestId) },
    body: JSON.stringify({ prompt: "  " })
  }), {
    AI: { async run() { called = true; return { image: "x" }; } }
  });
  assert.equal(response.status, 400);
  assert.equal(called, false);
});

test("image editing sends the reference image using FLUX.2 klein 4B multipart input", async () => {
  let usedModel = "";
  let formInput;
  const expectedBytes = new TextEncoder().encode("E".repeat(4096));
  const encodedOutput = btoa("E".repeat(4096));
  const inputBytes = new TextEncoder().encode("reference image bytes");
  const reference = "data:image/jpeg;base64," + btoa(String.fromCharCode(...inputBytes));
  const response = await worker.fetch(new Request("https://jarvis.example/image/edit", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "image-edit-" + (++requestId) },
    body: JSON.stringify({ prompt: "Make this a watercolor illustration.", image: reference })
  }), {
    AI: {
      async run(model, input) {
        usedModel = model;
        const wrapped = new Response(input.multipart.body, {
          headers: { "content-type": input.multipart.contentType }
        });
        formInput = await wrapped.formData();
        return { image: encodedOutput };
      }
    }
  });
  assert.equal(response.status, 200);
  assert.equal(usedModel, "@cf/black-forest-labs/flux-2-klein-4b");
  assert.equal(formInput.get("prompt"), "Make this a watercolor illustration.");
  assert.equal(formInput.get("width"), "1024");
  assert.equal(formInput.get("height"), "1024");
  assert.equal(formInput.get("input_image_0").size, inputBytes.length);
  assert.equal(response.headers.get("content-type"), "image/jpeg");
  assert.deepEqual(new Uint8Array(await response.arrayBuffer()), expectedBytes);
});

test("image editing preserves PNG and WebP MIME types for FLUX multipart input", async () => {
  const encodedOutput = btoa("E".repeat(4096));
  const cases = [
    { type: "png", mime: "image/png", extension: "png" },
    { type: "webp", mime: "image/webp", extension: "webp" }
  ];
  for (const item of cases) {
    let uploaded;
    const bytes = new Uint8Array([1, 2, 3, 4, 5]);
    const reference = `data:${item.mime};base64,${btoa(String.fromCharCode(...bytes))}`;
    const response = await worker.fetch(new Request("https://jarvis.example/image/edit", {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "CF-Connecting-IP": `image-edit-${item.type}-${++requestId}`
      },
      body: JSON.stringify({ prompt: "Apply a painterly style.", image: reference })
    }), {
      AI: {
        async run(model, input) {
          assert.equal(model, "@cf/black-forest-labs/flux-2-klein-4b");
          const wrapped = new Response(input.multipart.body, {
            headers: { "content-type": input.multipart.contentType }
          });
          uploaded = (await wrapped.formData()).get("input_image_0");
          return { image: encodedOutput };
        }
      }
    });
    assert.equal(response.status, 200);
    assert.equal(uploaded.type, item.mime);
    assert.equal(uploaded.name, `input.${item.extension}`);
    assert.deepEqual(new Uint8Array(await uploaded.arrayBuffer()), bytes);
  }
});

test("image editing rejects missing or oversized reference images", async () => {
  let called = false;
  const response = await worker.fetch(new Request("https://jarvis.example/image/edit", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "image-edit-empty-" + (++requestId) },
    body: JSON.stringify({ prompt: "Make it a watercolor painting.", image: "" })
  }), {
    AI: { async run() { called = true; return { image: btoa("invalid") }; } }
  });
  assert.equal(response.status, 400);
  assert.equal(called, false);
});


test("developer mode receives the expanded code-generation response budget", async () => {
  let received;
  const response = await worker.fetch(request("JARVIS_DEVELOPER: Return a compact JSON change set"), xkiroEnv("{}", (url, init) => {
    received = JSON.parse(init.body);
  }));
  assert.equal(response.status, 200);
  assert.equal(received.max_tokens, 1800);
});


test("normal chat exposes the real Android function tools to the model", async () => {
  let received;
  const response = await worker.fetch(request("Open YouTube and search for Minecraft PvP."), xkiroEnv("Tool decision.", (url, init) => {
    received = JSON.parse(init.body);
  }));
  assert.equal(response.status, 200);
  assert.equal(Array.isArray(received.tools), true);
  const names = received.tools.map(tool => tool.function.name);
  assert.ok(names.includes("launch_app"));
  assert.ok(names.includes("search_youtube"));
  assert.ok(names.includes("control_screen"));
  assert.ok(names.includes("generate_image"));
  assert.ok(names.includes("edit_image"));
  assert.ok(names.includes("dismiss_image"));
  assert.ok(names.includes("translate_text"));
  assert.ok(names.includes("run_diagnostics"));
  assert.ok(names.includes("start_voice_session"));
  assert.ok(names.includes("end_voice_session"));
  assert.ok(names.includes("manage_memory"));
  assert.ok(names.includes("manage_routines"));
  assert.ok(names.includes("visual_search"));
  assert.ok(names.includes("get_local_time"));
  assert.ok(names.includes("identify_playing_media"));
  assert.ok(names.includes("set_speech_language"));
  assert.ok(names.includes("local_utility"));
  assert.ok(names.includes("maps_directions"));
  assert.ok(names.includes("phone_finder"));
  assert.ok(names.includes("set_reminder"));
  assert.ok(names.includes("compose_sms"));
  assert.ok(names.includes("open_file_picker"));
  assert.ok(names.includes("run_phrase_shortcut"));
  assert.ok(!names.includes("search_snapchat"));
  assert.ok(!names.includes("open_snapchat_profile"));
  assert.ok(names.includes("launch_app"));
  assert.ok(names.includes("get_screen_context"));
  assert.ok(names.includes("control_screen"));
  assert.ok(names.includes("open_phone_dialer"));
  assert.ok(names.includes("open_android_settings"));
  assert.ok(names.includes("control_connected_pc"));
  assert.ok(names.includes("open_emergency_dialer"));
  assert.ok(names.includes("open_saved_emergency_contact"));
  assert.equal(received.tool_choice, "auto");
  assert.equal(received.parallel_tool_calls, false);
});

test("AI tool calls are returned to Android as structured requests", async () => {
  const response = await worker.fetch(request("Open YouTube."), {
    XKIRO_API_KEY: "test-secret",
    XKIRO_FETCH: async (_url, init) => {
      const payload = JSON.parse(init.body);
      assert.equal(payload.tools.some(tool => tool.function.name === "launch_app"), true);
      return new Response(JSON.stringify({
        choices: [{
          message: {
            role: "assistant",
            content: null,
            tool_calls: [{
              id: "call_open_youtube",
              type: "function",
              function: { name: "launch_app", arguments: JSON.stringify({ app_name: "YouTube" }) }
            }]
          },
          finish_reason: "tool_calls"
        }],
        usage: { prompt_tokens: 40, completion_tokens: 12 }
      }), { status: 200, headers: { "content-type": "application/json" } });
    }
  });
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.toolCalls.length, 1);
  assert.equal(data.toolCalls[0].name, "launch_app");
  assert.equal(data.toolCalls[0].id, "call_open_youtube");
  assert.equal(JSON.parse(data.toolCalls[0].arguments).app_name, "YouTube");
  assert.equal(data.assistantToolMessage.role, "assistant");
  assert.equal(data.reply, "");
});

test("image-edit requests can return an AI-selected edit_image tool call", async () => {
  const image = "data:image/jpeg;base64,ZmFrZQ==";
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "vision-edit-tool-" + (++requestId) },
    body: JSON.stringify({ message: "Please make this photo look like a watercolor painting.", image })
  }), {
    XKIRO_API_KEY: "test-secret",
    XKIRO_FETCH: async (_url, init) => {
      const payload = JSON.parse(init.body);
      assert.ok(payload.tools.some(tool => tool.function.name === "edit_image"));
      assert.equal(payload.tool_choice, "auto");
      return new Response(JSON.stringify({
        choices: [{
          message: {
            role: "assistant",
            content: null,
            tool_calls: [{
              id: "call_edit_image",
              type: "function",
              function: { name: "edit_image", arguments: JSON.stringify({ prompt: "Restyle the attached photograph as a watercolor painting." }) }
            }]
          }
        }]
      }), { status: 200, headers: { "content-type": "application/json" } });
    }
  });
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.toolCalls[0].name, "edit_image");
  assert.equal(JSON.parse(data.toolCalls[0].arguments).prompt, "Restyle the attached photograph as a watercolor painting.");
});

test("image-generation requests expose the generator as an AI-selected function tool", async () => {
  let received;
  const response = await worker.fetch(request("Make me a photo of a dog sitting beside a window."), {
    XKIRO_API_KEY: "test-secret",
    XKIRO_FETCH: async (_url, init) => {
      received = JSON.parse(init.body);
      return new Response(JSON.stringify({
        choices: [{
          message: {
            role: "assistant",
            content: null,
            tool_calls: [{
              id: "call_generate_image",
              type: "function",
              function: { name: "generate_image", arguments: JSON.stringify({ prompt: "A realistic dog sitting beside a sunlit window." }) }
            }]
          },
          finish_reason: "tool_calls"
        }]
      }), { status: 200, headers: { "content-type": "application/json" } });
    }
  });
  assert.equal(response.status, 200);
  assert.ok(received.tools.some(tool => tool.function.name === "generate_image"));
  const data = await response.json();
  assert.equal(data.toolCalls[0].name, "generate_image");
  assert.equal(JSON.parse(data.toolCalls[0].arguments).prompt, "A realistic dog sitting beside a sunlit window.");
});

test("AI can select the dismiss_image tool for a natural image-dismissal request", async () => {
  const response = await worker.fetch(request("Please remove the image from the screen."), {
    XKIRO_API_KEY: "test-secret",
    XKIRO_FETCH: async (_url, init) => {
      const payload = JSON.parse(init.body);
      assert.ok(payload.tools.some(tool => tool.function.name === "dismiss_image"));
      return new Response(JSON.stringify({
        choices: [{
          message: {
            role: "assistant",
            content: null,
            tool_calls: [{
              id: "call_dismiss_image",
              type: "function",
              function: { name: "dismiss_image", arguments: "{}" }
            }]
          }
        }]
      }), { status: 200, headers: { "content-type": "application/json" } });
    }
  });
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.toolCalls[0].name, "dismiss_image");
  assert.equal(data.toolCalls[0].id, "call_dismiss_image");
});

test("tool history accepts translation and image capabilities as real function calls", async () => {
  let received;
  const toolMessages = [
    {
      role: "assistant",
      content: null,
      tool_calls: [{
        id: "call_translate",
        type: "function",
        function: { name: "translate_text", arguments: JSON.stringify({ text: "Hello", target_language: "Farsi" }) }
      }]
    },
    { role: "tool", tool_call_id: "call_translate", content: "سلام" }
  ];
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "tool-translation-round-" + (++requestId) },
    body: JSON.stringify({ message: "Translate Hello to Farsi.", toolMessages })
  }), xkiroEnv("سلام", (_url, init) => { received = JSON.parse(init.body); }));
  assert.equal(response.status, 200);
  assert.equal(received.messages.at(-2).tool_calls[0].function.name, "translate_text");
  assert.equal(received.messages.at(-1).content, "سلام");
});

test("tool results are returned to the model in the next round", async () => {
  let received;
  const toolMessages = [
    {
      role: "assistant",
      content: null,
      tool_calls: [{
        id: "call_open_youtube",
        type: "function",
        function: { name: "launch_app", arguments: JSON.stringify({ app_name: "YouTube" }) }
      }]
    },
    { role: "tool", tool_call_id: "call_open_youtube", content: "Opened YouTube." }
  ];
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "tool-round-" + (++requestId) },
    body: JSON.stringify({ message: "Open YouTube.", toolMessages })
  }), xkiroEnv("YouTube is open.", (_url, init) => { received = JSON.parse(init.body); }));
  assert.equal(response.status, 200);
  assert.equal(received.model, "qwen/qwen3.8-max:free");
  assert.equal(received.messages.at(-2).role, "assistant");
  assert.equal(received.messages.at(-2).tool_calls[0].id, "call_open_youtube");
  assert.equal(received.messages.at(-1).role, "tool");
  assert.equal(received.messages.at(-1).content, "Opened YouTube.");
  assert.equal(received.tools.length > 0, true);
});

test("final tool-agent turn keeps tool results but disables further tool calls", async () => {
  let received;
  const toolMessages = [
    {
      role: "assistant",
      content: null,
      tool_calls: [{
        id: "call_weather",
        type: "function",
        function: { name: "get_weather", arguments: JSON.stringify({ city: "Phoenix" }) }
      }]
    },
    { role: "tool", tool_call_id: "call_weather", content: "Phoenix: sunny, 72 F." }
  ];
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "tool-final-" + (++requestId) },
    body: JSON.stringify({ message: "What's the weather?", toolMessages, allowTools: false })
  }), xkiroEnv("Phoenix is sunny and 72 F.", (_url, init) => { received = JSON.parse(init.body); }));
  assert.equal(response.status, 200);
  assert.equal(received.tools, undefined);
  assert.equal(received.messages.at(-1).role, "tool");
  assert.match(received.messages.at(-1).content, /72 F/);
});

test("translation requests do not expose Android action tools", async () => {
  let received;
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "no-tools-translation-" + (++requestId) },
    body: JSON.stringify({ message: "Translate hello to Farsi.", responseMode: "translation" })
  }), xkiroEnv("سلام", (_url, init) => { received = JSON.parse(init.body); }));
  assert.equal(response.status, 200);
  assert.equal(received.tools, undefined);
});

test("tool history rejects unsupported function names and malformed messages", async () => {
  const response = await worker.fetch(new Request("https://jarvis.example/command", {
    method: "POST",
    headers: { "content-type": "application/json", "CF-Connecting-IP": "bad-tool-history-" + (++requestId) },
    body: JSON.stringify({
      message: "continue",
      toolMessages: [{
        role: "assistant",
        content: null,
        tool_calls: [{
          id: "call_bad",
          type: "function",
          function: { name: "execute_shell", arguments: "{}" }
        }]
      }]
    })
  }), xkiroEnv("This must not run."));
  assert.equal(response.status, 400);
  assert.equal((await response.json()).code, "INVALID_TOOL_HISTORY");
});


test("live translation transcribes and translates a voice turn in one app request", async () => {
  let receivedModel = "";
  let receivedPayload;
  let whisperCalled = false;
  const audio = new Uint8Array(256).fill(7);
  const response = await worker.fetch(new Request("https://jarvis.example/voice/translate", {
    method: "POST",
    headers: {
      "content-type": "audio/wav",
      "X-Jarvis-Partner-Language": "Afghan Dari",
      "CF-Connecting-IP": "live-translation-" + (++requestId)
    },
    body: audio
  }), {
    AI: {
      async run(model, input) {
        whisperCalled = true;
        assert.equal(model, "@cf/openai/whisper-large-v3-turbo");
        assert.equal(input.task, "transcribe");
        return {
          text: "Hello, how are you?",
          transcription_info: { language: "english" }
        };
      }
    },
    XKIRO_API_KEY: "test-secret",
    XKIRO_FETCH: async (_url, init) => {
      receivedPayload = JSON.parse(init.body);
      receivedModel = receivedPayload.model;
      return new Response(JSON.stringify({
        choices: [{
          message: {
            role: "assistant",
            content: JSON.stringify({
              source_language_code: "eng",
              source_language_name: "English",
              translation: "سلام، چطور هستی؟"
            })
          }
        }]
      }), { status: 200, headers: { "content-type": "application/json" } });
    }
  });
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(whisperCalled, true);
  assert.equal(receivedModel, "qwen/qwen3.8-omni-flash:free");
  assert.equal(data.source_text, "Hello, how are you?");
  assert.equal(data.source_language_code, "en");
  assert.equal(data.target_language, "Afghan Dari");
  assert.equal(data.translation, "سلام، چطور هستی؟");
  assert.match(receivedPayload.messages[1].content, /Selected partner language: Afghan Dari/);
  assert.match(receivedPayload.messages[1].content, /Exact transcript/);
});

test("live translation rejects unsupported payloads before calling models", async () => {
  let called = false;
  const response = await worker.fetch(new Request("https://jarvis.example/voice/translate", {
    method: "POST",
    headers: { "content-type": "text/plain", "CF-Connecting-IP": "live-translation-invalid-" + (++requestId) },
    body: "not audio"
  }), {
    AI: { async run() { called = true; } },
    XKIRO_API_KEY: "test-secret",
    XKIRO_FETCH: async () => { called = true; throw new Error("should not run"); }
  });
  assert.equal(response.status, 415);
  assert.equal(called, false);
});

