import express from "express";

const app = express();
app.disable("x-powered-by");
app.use(express.json({ limit: "20kb" }));

const instructions = `You are JARVIS, a helpful, concise Android assistant.
Return JSON matching the supplied schema. Only create an action when the user clearly requests it.
Allowed actions: open_settings, open_youtube, web_search, open_app, set_alarm, set_timer, set_reminder, set_volume, set_brightness, send_sms, open_files, or no action.
For open_settings, open_youtube, web_search, open_app and open_files, confirmation may be false.
For set_alarm, value must be 24-hour HH:mm|label and confirmation must be true. Never guess the time.
For set_timer, value is seconds as an integer from 1 to 86400 and confirmation must be true.
For set_reminder, use the supplied device_time, timezone and epoch_ms to resolve an explicit future date/time. Encode value as epochMilliseconds|short reminder text. Always require confirmation. If date/time is ambiguous or missing, ask the user to clarify and return no action.
For set_volume, value is an integer percentage from 0 to 100.
For set_brightness, value is an integer percentage from 1 to 100 and confirmation must be true.
For send_sms, value is recipient phone number|message text. Always require confirmation. The Android app only opens the messaging composer. It never sends the message.
For open_files, value must be empty.
Never claim an action has completed. Android executes it and reports the result.
Never plan deleting files, payments, purchases, security changes, or other sensitive operations.
For open_app, use the exact installed app display name the user said. Never guess an app name or package.`;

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
          type: { type: "string", enum: ["", "open_settings", "open_youtube", "youtube_search", "web_search", "open_app", "set_alarm", "set_timer", "set_reminder", "set_volume", "set_brightness", "send_sms", "open_files"] },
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
    if (!message || message.length > 4000) return res.status(400).json({ error: "Message is empty or too long." });
    if (!process.env.OPENAI_API_KEY) return res.status(503).json({ error: "OPENAI_API_KEY is not configured on the server." });

    const upstream = await fetch("https://api.openai.com/v1/responses", {
      method: "POST",
      headers: { Authorization: `Bearer ${process.env.OPENAI_API_KEY}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        model: process.env.OPENAI_MODEL || "gpt-4.1-mini",
        instructions,
        input: JSON.stringify({
          message,
          recent_conversation: Array.isArray(req.body?.history) ? req.body.history.slice(-8).map(turn => ({
            user: String(turn?.user || "").slice(0, 1200),
            assistant: String(turn?.assistant || "").slice(0, 1600)
          })).filter(turn => turn.user && turn.assistant) : [],
          device_time: String(req.body?.device_time || ""),
          timezone: String(req.body?.timezone || "UTC"),
          epoch_ms: Number(req.body?.epoch_ms || 0)
        }),
        text: { format: responseFormat }
      })
    });

    const data = await upstream.json().catch(() => ({}));
    if (!upstream.ok) return res.status(upstream.status >= 400 && upstream.status < 600 ? upstream.status : 502)
      .json({ error: data?.error?.message || "AI request failed." });

    const output = (data.output || []).flatMap(item => item.content || [])
      .filter(part => part.type === "output_text").map(part => part.text).join("");
    let parsed;
    try { parsed = JSON.parse(output); }
    catch { return res.status(502).json({ error: "The AI returned an unreadable response. Please retry." }); }

    const rawAction = parsed.action || {};
    const allowed = new Set(["", "open_settings", "open_youtube", "youtube_search", "web_search", "open_app", "set_alarm", "set_timer", "set_reminder", "set_volume", "set_brightness", "send_sms", "open_files"]);
    let type = allowed.has(rawAction.type) ? rawAction.type : "";
    let value = String(rawAction.value || "").slice(0, 1200);
    const alarmParts = value.split("|");
    const reminderParts = value.split("|");
    const smsParts = value.split("|");
    const invalid =
      (type === "set_alarm" && !( /^([01][0-9]|2[0-3]):[0-5][0-9]$/.test(alarmParts[0]) && alarmParts.length === 2 && alarmParts[1].length <= 80)) ||
      (type === "set_timer" && (!/^[0-9]{1,5}$/.test(value) || Number(value) < 1 || Number(value) > 86400)) ||
      (type === "set_reminder" && !( /^[0-9]{13}$/.test(reminderParts[0]) && reminderParts.length === 2 && reminderParts[1].length >= 1 && reminderParts[1].length <= 180)) ||
      (type === "set_volume" && (!/^[0-9]{1,3}$/.test(value) || Number(value) > 100)) ||
      (type === "set_brightness" && (!/^[0-9]{1,3}$/.test(value) || Number(value) < 1 || Number(value) > 100)) ||
      (type === "send_sms" && !( /^[+0-9 ()-]{3,40}$/.test(smsParts[0]) && smsParts.length === 2 && smsParts[1].length >= 1 && smsParts[1].length <= 1000)) ||
      (type === "open_files" && value.length > 0);
    if (invalid) { type = ""; value = ""; }
    res.json({
      reply: String(parsed.reply || "I don't have a response.").slice(0, 4000),
      action: {
        type,
        value,
        requires_confirmation: ["set_alarm", "set_timer", "set_reminder", "send_sms", "set_brightness"].includes(type) || rawAction.requires_confirmation !== false
      }
    });
  } catch (error) {
    console.error("JARVIS command error:", error?.message || error);
    res.status(500).json({ error: "Unable to process the request. Check the backend logs." });
  }
});

app.get("/health", (_req, res) => res.json({
  status: "ok", service: "jarvis-backend", version: "0.9.1",
  aiConfigured: Boolean(process.env.OPENAI_API_KEY)
}));

app.listen(process.env.PORT || 3000, "0.0.0.0", () => console.log("JARVIS backend listening"));
