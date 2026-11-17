import express from "express";

const app = express();
app.use(express.json({ limit: "20kb" }));

const instructions = `You are JARVIS, a helpful, concise AI assistant.
Return only valid JSON:
{"reply":"natural language response","action":{"type":"","value":"","requires_confirmation":true}}
Allowed action types: open_settings, open_youtube, web_search, open_app.
Use an empty action type when no phone action is requested.
Only create an action when the user clearly requests it.
For opening Settings, YouTube, web search, or a specified app, requires_confirmation may be false.
Never claim an action has completed. The Android app executes it and reports the result.
Do not plan sending messages, deleting files, payments, purchases, security changes, or other sensitive operations. Explain those actions are not enabled.
For open_app, value must be an exact Android package name supplied by the user. Never guess it.`;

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
        input: message
      })
    });
    const data = await upstream.json();
    if (!upstream.ok) return res.status(upstream.status).json({ error: data?.error?.message || "AI request failed." });

    const output = (data.output || []).flatMap(item => item.content || [])
      .filter(part => part.type === "output_text").map(part => part.text).join("\n");
    const parsed = JSON.parse(output);
    if (typeof parsed.reply !== "string") return res.status(502).json({ error: "Invalid AI response." });

    const allowed = new Set(["", "open_settings", "open_youtube", "web_search", "open_app"]);
    const rawAction = parsed.action || {};
    const type = allowed.has(rawAction.type || "") ? (rawAction.type || "") : "";
    res.json({
      reply: parsed.reply.slice(0, 4000),
      action: {
        type,
        value: String(rawAction.value || "").slice(0, 300),
        requires_confirmation: rawAction.requires_confirmation !== false
      }
    });
  } catch {
    res.status(500).json({ error: "Unable to process the request." });
  }
});

app.get("/health", (_req, res) => res.json({ status: "ok" }));
app.listen(process.env.PORT || 3000, () => console.log("JARVIS backend listening"));
