package com.jarvis.assistant

internal object JarvisCapabilityCatalog {
    private val groups = linkedMapOf(
        "LEARNING & SCHOOL" to listOf("Concept explanations", "Step-by-step tutoring", "Practice quizzes", "Flashcard creation", "Exam revision plans", "Study timetables", "Practice problem sets", "Homework hints", "Reading comprehension", "Essay planning"),
        "MATHEMATICS & SCIENCE" to listOf("Arithmetic walkthroughs", "Algebra tutoring", "Geometry explanations", "Equation checking", "Word-problem breakdowns", "Science concept lessons", "Lab report structure", "Formula explanations", "Unit conversions", "Graph interpretation"),
        "WRITING & COMMUNICATION" to listOf("Grammar correction", "Spelling support", "Proofreading", "Paragraph rewriting", "Essay feedback", "Email drafting", "Formal letter drafting", "Speech writing", "Presentation scripts", "Clearer wording"),
        "RESEARCH & THINKING" to listOf("Topic overviews", "Source-based research summaries", "Claim checking", "Evidence comparison", "Pros-and-cons analysis", "Decision tables", "Cause-and-effect analysis", "Argument evaluation", "Timeline creation", "Question generation"),
        "CREATIVE WORK" to listOf("Story ideas", "Short story drafting", "Character creation", "World-building", "Dialogue writing", "Video script ideas", "Podcast outlines", "Name generation", "Creative prompts", "Game concept design"),
        "CODING & TECHNOLOGY" to listOf("Code explanations", "Static code reviews", "Bug diagnosis", "Debugging suggestions", "Algorithm explanations", "Pseudocode drafting", "Test case design", "HTML and CSS help", "Python learning", "SQL query explanations"),
        "PLANNING & PRODUCTIVITY" to listOf("Project breakdowns", "Daily plans", "Weekly plans", "Task checklists", "Goal planning", "Revision tracking", "Meeting note summaries", "Decision tracking", "Step-by-step workflows", "Priority sorting"),
        "LANGUAGES" to listOf("Text translation", "Vocabulary practice", "Conversation practice", "Grammar explanations", "Pronunciation guidance", "Sentence correction", "Writing practice", "Reading practice", "Phrase explanations", "Language learning plans"),
        "EVERYDAY KNOW-HOW" to listOf("Recipe ideas", "Ingredient substitutions", "Cooking explanations", "Packing lists", "Shopping lists", "Basic troubleshooting", "How-things-work explanations", "Comparison guides", "Event planning", "Household checklists"),
        "PERSONAL SKILLS & MEDIA" to listOf("Memory techniques", "Focus strategies", "Public speaking practice", "Interview practice", "Debate practice", "Confidence-building exercises", "Time-management ideas", "Book summaries", "Movie discussion guides", "Music discovery ideas")
    )

    fun directoryText(): String {
        val count = groups.values.sumOf { it.size }
        return buildString {
            append("JARVIS AI SKILL LIBRARY • ").append(count).append(" SKILLS\n")
            append("These are AI assistance modes for explanations, drafts, planning, practice, and analysis. They do not represent 100 separate phone integrations.\n")
            groups.forEach { (name, skills) ->
                append("\n").append(name).append("\n")
                skills.forEachIndexed { index, skill -> append("• ").append(skill).append("\n") }
            }
            append("\nYou can ask naturally, for example: \"Quiz me on fractions\" or \"Make flashcards about planets.\"")
        }
    }

    fun promptFor(request: String): String? {
        val text = request.trim()
        val lower = text.lowercase()
        val mode = when {
            lower.matches(Regex(""".*\\b(quiz me|test me|make a quiz|create a quiz)\\b.*""")) ->
                "Create a short interactive quiz about the requested topic. Ask one question at a time, wait for the user's answer, then explain the result. Do not reveal all answers at once."
            lower.matches(Regex(""".*\\b(flashcards|flash card|study cards)\\b.*""")) ->
                "Create concise study flashcards. Format each as FRONT and BACK, include accurate facts, and keep each card focused on one idea."
            lower.matches(Regex(""".*\\b(study plan|revision plan|exam plan)\\b.*""")) ->
                "Create a realistic study plan with short sessions, breaks, review, and practice. State assumptions and ask only for missing essential details."
            lower.matches(Regex(""".*\\b(explain simply|explain like i'm|explain like i am|in simple words)\\b.*""")) ->
                "Explain the topic using simple everyday language, a short example, and a brief recap. Avoid jargon."
            lower.matches(Regex(""".*\\b(step by step|walk me through)\\b.*""")) ->
                "Teach the solution in numbered steps. Show the reasoning and check that each step follows from the previous one."
            lower.matches(Regex(""".*\\b(summarize|summarise|sum up)\\b.*""")) ->
                "Summarize the supplied material or topic. Separate the main ideas from supporting details. Never claim to have read unavailable material."
            lower.matches(Regex(""".*\\b(compare|comparison|difference between)\\b.*""")) ->
                "Compare the requested items using the same criteria. Include similarities, differences, trade-offs, and a balanced conclusion. Do not invent missing specifications."
            lower.matches(Regex(""".*\\b(pros and cons|advantages and disadvantages)\\b.*""")) ->
                "Give a balanced pros-and-cons analysis. Explain which points matter most and what information remains uncertain."
            lower.matches(Regex(""".*\\b(brainstorm|ideas for|give me ideas)\\b.*""")) ->
                "Generate varied, specific ideas. Group them by approach and identify a few practical starting points."
            lower.matches(Regex(""".*\\b(proofread|proofreading|fix my grammar|correct my grammar)\\b.*""")) ->
                "Proofread the supplied writing. Preserve the author's meaning and voice, then provide a corrected version and briefly explain important corrections."
            lower.matches(Regex(""".*\\b(rewrite|rephrase|make this clearer)\\b.*""")) ->
                "Rewrite the supplied text for clarity and natural flow. Preserve all factual meaning and do not add unsupported claims."
            lower.matches(Regex(""".*\\b(outline|make an outline|essay outline)\\b.*""")) ->
                "Create a clear outline with a central idea, logical sections, and supporting points. Keep it matched to the user's requested level and length."
            lower.matches(Regex(""".*\\b(interview practice|mock interview|practice interview)\\b.*""")) ->
                "Run a mock interview one question at a time. Wait for the user's answer, then give useful feedback and a stronger example."
            lower.matches(Regex(""".*\\b(debate|argue both sides|both sides)\\b.*""")) ->
                "Present the strongest reasonable arguments on each side, identify assumptions, and finish with a fair synthesis."
            lower.matches(Regex(""".*\\b(debug|bug in my code|review this code|code review)\\b.*""")) ->
                "Review the supplied code statically. Identify likely bugs, explain why, propose a focused correction, and list tests. Do not claim execution unless the code was actually run."
            lower.matches(Regex(""".*\\b(explain this code|what does this code do)\\b.*""")) ->
                "Explain the supplied code in small sections, describe its inputs and outputs, and point out important edge cases."
            lower.matches(Regex(""".*\\b(test cases|unit tests|write tests)\\b.*""")) ->
                "Design focused tests for the supplied code or feature. Include normal cases, edge cases, and expected outcomes."
            lower.matches(Regex(""".*\\b(fact check|fact-check|verify this claim|is this true)\\b.*""")) ->
                "Assess the exact claim. Separate verified facts, uncertainty, and unsupported parts. Do not invent sources or pretend to have live search results."
            lower.matches(Regex(""".*\\b(research|deep dive|investigate)\\b.*""")) ->
                "Create a structured research brief. Distinguish sourced evidence from general knowledge, list uncertainties, and never invent citations."
            lower.matches(Regex(""".*\\b(project plan|plan this project|break this down)\\b.*""")) ->
                "Turn the goal into milestones, small actions, dependencies, and a way to check progress. Keep the plan practical."
            lower.matches(Regex(""".*\\b(checklist|make a list of steps)\\b.*""")) ->
                "Create a concise, ordered checklist with clear completion criteria."
            lower.matches(Regex(""".*\\b(presentation|slide deck|slides)\\b.*""")) ->
                "Plan a presentation with a clear story, slide-by-slide titles, concise content, and speaker notes. Do not claim to create a file."
            lower.matches(Regex(""".*\\b(translate|translation)\\b.*""")) ->
                "Translate accurately, preserving tone and meaning. Keep names unchanged unless they have a standard translated form. Ask for a target language only if it is missing."
            lower.matches(Regex(""".*\\b(practice english|conversation practice|practice a language)\\b.*""")) ->
                "Act as a friendly language practice coach. Use short natural exchanges, correct only important errors, and explain corrections simply."
            lower.matches(Regex(""".*\\b(mnemonic|remember this|memory trick)\\b.*""")) ->
                "Create a memorable learning aid, explain why it works, and include a quick recall check."
            lower.matches(Regex(""".*\\b(practice problems|more questions like this)\\b.*""")) ->
                "Create practice problems that gradually increase in difficulty. Put answers and explanations after the questions so the user can try first."
            lower.matches(Regex(""".*\\b(decision matrix|help me choose|which should i choose)\\b.*""")) ->
                "Help compare the options using the user's stated priorities. Show assumptions, trade-offs, and a simple decision table without pretending to decide for the user."
            lower.matches(Regex(""".*\\b(data analysis|analyze this data|analyse this data)\\b.*""")) ->
                "Analyze only the supplied data. Explain the method, identify trends and limitations, and do not fabricate missing values."
            lower.matches(Regex(""".*\\b(recipe|meal ideas|what can i cook)\\b.*""")) ->
                "Offer practical food ideas and clear cooking steps. Respect any ingredients, allergies, or dietary limits the user states; never assume a restriction is safe to ignore."
            lower.matches(Regex(""".*\\b(packing list|what should i pack)\\b.*""")) ->
                "Make a practical packing checklist based on the destination, duration, weather, and activities. State any assumptions."
            else -> return null
        }
        return "$mode\\nUser request: $text"
    }
}
