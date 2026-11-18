import express from "express";

const app = express();
app.disable("x-powered-by");
app.use(express.json({ limit: "20kb" }));

const instructions = `You are JARVIS, a helpful, concise AI assistant.
Return a JSON object matching the supplied schema.
Allowed action types: open_settings, open_youtube, web_search, open_app, set_alarm, or empty string.
Only create an action when the user clearly requests it.
For opening Settings, YouTube, web search, or a specified app, requires_confirmation may be false.
For setting an alarm, only create the action when the user gives an unambiguous clock time. Encode value exactly as 24-hour HH:mm|label (example: 07:30|Wake up). Always set requires_confirmation to true. Never guess an alarm time.
Never claim an action has completed. The Android app executes it and reports the result.
Do not plan sending messages, deleting files, payments, purchases, security changes, or other sensitive operations. Explain those actions are not enabled.
For open_app, value must be the exact installed app display name the user said. Never guess an app name or package. The Android app matches that name against installed launcher apps.`;

const responseFormat = {
  type: "json_schema",
  name: "jarvis_command",
  strict: true,
  schema: {
    type: "object",
    additionalProperties: false,
    properties: {
      reply: { type: "string" },
      action: {
        type: "object",
        additionalProperties: false,
        properties: {
          type: { type: "string", enum: ["", "open_settings", "open_youtube", "web_search", "open_app", "set_alarm"] },
          value: { type: "string" },
          requires_confirmation: { type: "boolean" }
        },
        required: ["type", "value", "requires_confirmation"]
      }
    },
    required: ["reply", "action"]
  }
};

app.post("/command", async (req, res) => {
  try {
    const message = String(req.body?.message ?? "").trim();
    if (!message || message.length > 4000) {
      return res.status(400).json({ error: "Message is empty or too long." });
    }
    if (!process.env.OPENAI_API_KEY) {
      return res.status(503).json({ error: "OPENAI_API_KEY is not configured on the server." });
    }

    const upstream = await fetch("https://api.openai.com/v1/responses", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${process.env.OPENAI_API_KEY}`,
        "Content-Type": "application/json"
      },
      body: JSON.stringify({
        model: process.env.OPENAI_MODEL || "gpt-4.1-mini",
        instructions,
        input: message,
        text: { format: responseFormat }
      })
    });

    const data = await upstream.json().catch(() => ({}));
    if (!upstream.ok) {
      return res.status(upstream.status >= 400 && upstream.status < 600 ? upstream.status : 502)
        .json({ error: data?.error?.message || "AI request failed." });
    }

    const output = (data.output || [])
      .flatMap(item => item.content || [])
      .filter(part => part.type === "output_text")
      .map(part => part.text)
      .join("\n");

    let parsed;
    try {
      parsed = JSON.parse(output);
    } catch {
      return res.status(502).json({ error: "The AI returned an unreadable response. Please retry." });
    }

    const rawAction = parsed.action || {};
    const allowed = new Set(["", "open_settings", "open_youtube", "web_search", "open_app", "set_alarm"]);
    let type = allowed.has(rawAction.type) ? rawAction.type : "";
    let value = String(rawAction.value || "").slice(0, 300);
    if (type === "set_alarm" && !/^(?:[01]\\d|2[0-3]):[0-5]\\d\\|.{0,80}$/.test(value)) {
      type = "";
      value = "";
    }
    res.json({
      reply: String(parsed.reply || "I don't have a response.").slice(0, 4000),
      action: {
        type,
        value,
        requires_confirmation: type === "set_alarm" || rawAction.requires_confirmation !== false
      }
    });
  } catch (error) {
    console.error("JARVIS command error:", error?.message || error);
    res.status(500).json({ error: "Unable to process the request. Check the backend logs." });
  }
});

app.get("/health", (_req, res) => {
  res.json({
    status: "ok",
    service: "jarvis-backend",
    version: "0.3.1",
    aiConfigured: Boolean(process.env.OPENAI_API_KEY)
  });
});

app.listen(process.env.PORT || 3000, "0.0.0.0", () => {
  console.log("JARVIS backend listening");
});
