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

test("Workers AI structured object response is parsed and returned", async () => {
  let received;
  const env = {
    AI: {
      async run(model, input) {
        received = { model, input };
        return {
          response: {
            reply: "Hello from hosted JARVIS.",
            action: { type: "", value: "", requires_confirmation: false }
          }
        };
      }
    }
  };
  const response = await worker.fetch(commandRequest(), env);
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.reply, "Hello from hosted JARVIS.");
  assert.equal(data.action.type, "");
  assert.equal(received.model, "@cf/meta/llama-3.1-8b-instruct-fast");
  assert.equal(received.input.response_format.type, "json_schema");
  assert.match(received.input.messages[0].content, /ordinary conversation/i);
  assert.match(received.input.messages[0].content, /follow-up questions/i);
  assert.equal(received.input.response_format.json_schema.properties.reply.type, "string");
  assert.equal(received.input.messages.some(turn => turn.content === "Earlier question"), true);
});

test("Workers AI JSON string response is also accepted", async () => {
  const env = {
    AI: {
      async run() {
        return { response: JSON.stringify({
          reply: "String response works.",
          action: { type: "", value: "", requires_confirmation: false }
        }) };
      }
    }
  };
  const response = await worker.fetch(commandRequest("test string parsing"), env);
  assert.equal(response.status, 200);
  assert.equal((await response.json()).reply, "String response works.");
});

test("missing provider reports a clear 503", async () => {
  const response = await worker.fetch(commandRequest("test missing provider"), {});
  assert.equal(response.status, 503);
  assert.match((await response.json()).error, /No AI provider is configured/);
});
