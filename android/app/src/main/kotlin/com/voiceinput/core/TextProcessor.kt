package com.voiceinput.core

/**
 * Handles text processing operations such as filtering and formatting.
 *
 * This is a direct port of the Python TextProcessor from desktop/voice_input_service/utils/text_processor.py
 * The goal is to maintain identical behavior across platforms.
 *
 * Processing Pipeline:
 * 1. filterHallucinations() - Remove Whisper artifacts
 * 2. formatStructuredData() - Convert spoken patterns to symbols (emails, URLs, etc.)
 * 3. applyPunctuation() - Future: voice commands for punctuation
 * 4. fixCapitalization() - Future: smart capitalization
 *
 * @param minWords Minimum number of words to consider a valid utterance (default: 2)
 * @param enableSmartFormatting Enable email/URL/phone formatting (default: true)
 */
class TextProcessor(
    private val minWords: Int = 2,
    private var enableSmartFormatting: Boolean = true
) {

    companion object {
        // Maximum overlap length to prevent excessive searching
        private const val MAX_OVERLAP = 80

        private const val TOP_LEVEL_DOMAINS = "com|org|net|edu|gov|io|co|uk|de|fr|jp|cn|bg|eu"

        // Regular expression for matching timestamp patterns from whisper.cpp
        // Pattern: [00:00:00.000 --> 00:00:05.000]
        private val TIMESTAMP_PATTERN = Regex("""\[\d{2}:\d{2}:\d{2}\.\d{3}\s+-->\s+\d{2}:\d{2}:\d{2}\.\d{3}\]\s*""")
    }

    // Custom vocabulary corrections (personalized)
    // Maps common misrecognitions to correct terms
    private val customVocabulary = mapOf(
        // Personal identifiers (GitHub username)
        "nitiocard" to "Nydiokar",
        "nydiokar" to "Nydiokar",  // Already correct but ensure capitalization
        "need yocar" to "Nydiokar",
        "need your car" to "Nydiokar",
        "netiocard" to "Nydiokar",
        "knitiocard" to "Nydiokar",

        // Add more as you discover them
        // "some wrong phrase" to "correct phrase"
    )

    // Sign-offs from the videos Whisper was trained on. Never dictated, so removed wherever a text starts or ends with one.
    private val videoPhrases =
        "thanks for watching|thank you for watching|don't forget to subscribe|like and subscribe|see you in the next video"

    // Whisper also writes these over silence, but people say them too: removed only as a sentence of their own.
    private val silencePhrases =
        "thanks for listening|thank you|thanks|goodbye|bye bye|see you|welcome|hello everyone|hi everyone|" +
            "subscribe to|click the|check out|in this video|in today's video"

    private val videoStart = Regex("""^(?:$videoPhrases)\b[\s.!?,]*""", RegexOption.IGNORE_CASE)
    private val videoEnd = Regex("""[\s.!?,]*\b(?:$videoPhrases)[\s.!?,]*$""", RegexOption.IGNORE_CASE)
    private val onlySilencePhrase = Regex("""^(?:$silencePhrases)[\s.!?,]*$""", RegexOption.IGNORE_CASE)
    private val silenceStart = Regex("""^(?:$silencePhrases)[.!?]+\s+""", RegexOption.IGNORE_CASE)
    private val silenceEnd = Regex("""(?<=[.!?])\s+(?:$silencePhrases)[.!?]*$""", RegexOption.IGNORE_CASE)

    // "[BLANK_AUDIO]", "[ Silence ]", "(soft music)": sounds Whisper describes. Real text can hold a round-bracketed
    // aside, so those count only when there is nothing else.
    private val soundNote = Regex("""\[[A-Za-z_ ]+\]""")
    private val onlySoundNotes = Regex("""^(?:\([A-Za-z_ ]+\)[\s.]*)+$""")

    /**
     * Remove whisper.cpp timestamp markers from text.
     *
     * @param text Text potentially containing timestamp markers
     * @return Text with timestamp markers removed
     */
    fun removeTimestamps(text: String): String {
        if (text.isEmpty()) return ""

        // Remove timestamp markers using regex
        var cleanText = TIMESTAMP_PATTERN.replace(text, "")

        // Replace multiple spaces with single space and trim
        cleanText = cleanText.replace(Regex("""\s+"""), " ").trim()

        return cleanText
    }

    /**
     * Filter out common hallucinated phrases from Whisper.
     *
     * @param text Text to filter
     * @return Filtered text
     */
    fun filterHallucinations(text: String): String {
        val speech = removeTimestamps(soundNote.replace(removeTimestamps(text), " "))
        if (onlySoundNotes.matches(speech) || onlySilencePhrase.matches(speech)) return ""

        return listOf(videoStart, videoEnd, silenceStart, silenceEnd)
            .fold(speech) { rest, pattern -> pattern.replace(rest, "") }
            .trim()
    }

    /**
     * Check if a transcription result is a valid utterance.
     *
     * @param text Text to check
     * @return True if valid, False otherwise
     */
    fun isValidUtterance(text: String): Boolean {
        // First remove timestamps
        val cleanText = removeTimestamps(text)

        if (cleanText.isEmpty()) return false

        // Special case: If it contains @ or common TLDs, it's likely structured data (email/URL)
        // and should be considered valid even if it's "one word"
        if (cleanText.contains("@") ||
            cleanText.contains(".com") ||
            cleanText.contains(".org") ||
            cleanText.contains(".net")) {
            return true
        }

        // Check word count for regular text
        val wordCount = cleanText.split(Regex("""\s+""")).size
        return wordCount >= minWords
    }

    /**
     * Format a transcript for display or saving.
     *
     * @param text Text to format
     * @return Formatted text
     */
    fun formatTranscript(text: String): String {
        if (text.isEmpty()) return ""

        // Remove timestamps
        var formattedText = removeTimestamps(text)
        if (formattedText.isEmpty()) return ""

        formattedText = spaceSentences(formattedText)
        return sentenceStart.replace(formattedText) { it.value.uppercase() }
    }

    /**
     * Append new text to accumulated text intelligently.
     *
     * Handles potential overlaps, ensures proper spacing and capitalization.
     *
     * @param accumulated Existing accumulated text
     * @param newText New text to append
     * @param mayOverlap Whether [newText] can repeat the end of [accumulated], as Whisper's overlapping windows do.
     *   Without overlap a repetition was spoken.
     * @return Updated accumulated text
     */
    fun appendText(accumulated: String, newText: String, mayOverlap: Boolean = true): String {
        if (newText.isEmpty()) return accumulated

        // Normalize only boundary artifacts; avoid reformatting the whole chunk aggressively.
        val formattedNewText = spaceSentences(newText.trim())

        if (formattedNewText.isEmpty()) return accumulated

        if (accumulated.isEmpty()) {
            // If accumulated is empty, return formatted new text
            return formatTranscript(formattedNewText)
        }

        val normalizedAccumulated = spaceSentences(accumulated.trimEnd())
        val overlapWords = if (mayOverlap) findWordOverlap(normalizedAccumulated, formattedNewText) else 0
        val newChunkWithoutOverlap = dropLeadingWords(formattedNewText, overlapWords)
        if (newChunkWithoutOverlap.isEmpty()) {
            return normalizedAccumulated
        }

        var result = normalizedAccumulated.trimEnd()
        val appendPart = adaptChunkLeadingCase(result, newChunkWithoutOverlap)
        val separator = determineChunkSeparator(result, appendPart)
        return spaceSentences("$result$separator$appendPart")
    }

    private fun determineChunkSeparator(accumulated: String, newText: String): String {
        val lastCharAcc = accumulated.lastOrNull() ?: return ""
        val firstCharNew = newText.firstOrNull() ?: return ""

        if (lastCharAcc.isWhitespace() || firstCharNew.isWhitespace()) return ""
        if (firstCharNew in ".,?!:;)]}") return ""
        if (lastCharAcc in "([{\"'") return ""

        return if (lastCharAcc.isLetterOrDigit() && firstCharNew.isLetterOrDigit()) " " else " "
    }

    private fun adaptChunkLeadingCase(accumulated: String, newText: String): String {
        if (newText.isEmpty()) return newText

        val previousChar = accumulated.trimEnd().lastOrNull() ?: return newText
        if (previousChar in ".!?") {
            return newText.replaceFirstChar { it.uppercase() }
        }

        val firstWord = newText.takeWhile { !it.isWhitespace() }
        if (firstWord.length < 2) {
            return newText
        }

        val shouldLowercaseStarter =
            firstWord.first().isUpperCase() &&
            firstWord.getOrNull(1)?.isLowerCase() == true &&
            firstWord.lowercase() in boundaryContinuationWords

        return if (shouldLowercaseStarter) {
            firstWord.replaceFirstChar { it.lowercase() } + newText.substring(firstWord.length)
        } else {
            newText
        }
    }

    private fun findWordOverlap(accumulated: String, newText: String): Int {
        val accumulatedWords = tokenizeForBoundaryMatch(accumulated)
        val newWords = tokenizeForBoundaryMatch(newText)
        val maxWords = minOf(accumulatedWords.size, newWords.size, 12)

        for (overlap in maxWords downTo 2) {
            if (accumulatedWords.takeLast(overlap) == newWords.take(overlap)) {
                return overlap
            }
        }
        return 0
    }

    private fun dropLeadingWords(text: String, wordsToDrop: Int): String {
        if (wordsToDrop <= 0) return text.trim()

        var index = 0
        var dropped = 0
        while (index < text.length && dropped < wordsToDrop) {
            while (index < text.length && text[index].isWhitespace()) {
                index++
            }
            while (index < text.length && !text[index].isWhitespace()) {
                index++
            }
            dropped++
        }
        return text.substring(index).trimStart()
    }

    private fun tokenizeForBoundaryMatch(text: String): List<String> {
        return text
            .lowercase()
            .replace(Regex("""[^\p{L}\p{N}'\s-]"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.isNotEmpty() }
            .takeLast(MAX_OVERLAP)
    }

    /** "Hello.World" -> "Hello. World", but not "GitHub", "Node.js", "example.com" or "3.5". */
    private fun spaceSentences(text: String): String =
        text.replace(missingSpace, " ").replace(Regex("""\s+"""), " ").trim()

    private val missingSpace = Regex("""(?<=\p{Ll}[.!?])(?=\p{Lu})|(?<=\p{L},)(?=\p{L})""")
    // After one letter the dot is an abbreviation, not the end of a sentence: "1990 г. поради", "т.е. като".
    private val sentenceStart = Regex("""(?:^|(?<=[\p{L}\p{N}]{2}[.!?]\s))\p{Ll}""")

    /**
     * Format structured data like emails, URLs, and phone numbers.
     * Converts spoken patterns to their symbolic forms.
     *
     * Examples:
     * - "john at gmail dot com" → "john@gmail.com"
     * - "google dot com" → "google.com"
     * - "www dot example dot org" → "www.example.org"
     *
     * @param text Text to format
     * @return Text with structured data formatted
     */
    fun formatStructuredData(text: String): String {
        if (!enableSmartFormatting || text.isEmpty()) return text

        var result = text

        // Apply email formatting
        result = formatEmails(result)

        // Apply URL formatting
        result = formatURLs(result)

        // Future: phone numbers, addresses, etc.

        return result
    }

    /**
     * Format email addresses from spoken form: "john dot smith at gmail dot com" → "john.smith@gmail.com".
     * Engines often write the domain themselves, so "john at gmail.com" counts too, for mail hosts only:
     * "the talk at example.com" is not an address. Every other "at" and "dot" is an ordinary word.
     */
    private fun formatEmails(text: String): String {
        val spoken = spokenEmail.replace(text) { match ->
            match.value.replace(atWord, "@").replace(dotWord, ".")
        }
        return writtenEmail.replace(spoken) { match -> match.value.replace(atWord, "@").replace(dotWord, ".") }
    }

    private val atWord = Regex("""\s+at\s+""", RegexOption.IGNORE_CASE)
    private val dotWord = Regex("""\s+dot\s+""", RegexOption.IGNORE_CASE)
    private val spokenEmail = Regex(
        """\b\w+(?:\s+dot\s+\w+)*\s+at\s+\w+(?:\s+dot\s+\w+)*\s+dot\s+(?:$TOP_LEVEL_DOMAINS)\b""",
        RegexOption.IGNORE_CASE
    )
    private val writtenEmail = Regex(
        """\b[\w.]+(?:\s+dot\s+\w+)*\s+at\s+(?:gmail|outlook|hotmail|yahoo|icloud|proton|protonmail|abv)\.\w+\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Format URLs from spoken form.
     * Pattern: "www dot example dot com" → "www.example.com"
     */
    private fun formatURLs(text: String): String {
        var result = text

        // Pattern 1: URLs starting with www
        // "www dot google dot com"
        val wwwPattern = Regex(
            """\bw+\s+w+\s+w+\s+dot\s+[\w]+(?:\s+dot\s+[\w]+)+""",
            RegexOption.IGNORE_CASE
        )

        result = wwwPattern.replace(result) { match ->
            match.value
                .replace(Regex("""\bw+\s+w+\s+w+\b""", RegexOption.IGNORE_CASE), "www")
                .replace(Regex("""\s+dot\s+""", RegexOption.IGNORE_CASE), ".")
                .replace(Regex("""\s+"""), "")
        }

        // Pattern 2: Simple domain names
        // "google dot com", "github dot io"
        val domainPattern = Regex(
            """\b[\w]+\s+dot\s+(?:$TOP_LEVEL_DOMAINS)\b""",
            RegexOption.IGNORE_CASE
        )

        result = domainPattern.replace(result) { match ->
            match.value
                .replace(Regex("""\s+dot\s+""", RegexOption.IGNORE_CASE), ".")
                .replace(Regex("""\s+"""), "")
        }

        // Pattern 3: URLs with protocol
        // "https colon slash slash google dot com"
        val protocolPattern = Regex(
            """\b(https?|ftp)\s+colon\s+slash\s+slash\s+[\w]+(?:\s+dot\s+[\w]+)+""",
            RegexOption.IGNORE_CASE
        )

        result = protocolPattern.replace(result) { match ->
            match.value
                .replace(Regex("""\s+colon\s+""", RegexOption.IGNORE_CASE), ":")
                .replace(Regex("""\s+slash\s+""", RegexOption.IGNORE_CASE), "/")
                .replace(Regex("""\s+dot\s+""", RegexOption.IGNORE_CASE), ".")
                .replace(Regex("""\s+"""), "")
        }

        // Clean up
        result = result.replace(Regex("""\s+"""), " ").trim()

        return result
    }

    /**
     * Apply custom vocabulary corrections.
     * Replaces commonly misrecognized phrases with correct ones.
     *
     * Examples:
     * - "nitiocard" → "Nydiokar"
     * - "need yocar" → "Nydiokar"
     */
    private fun applyCustomVocabulary(text: String): String {
        var result = text

        // Apply case-insensitive replacements
        for ((wrong, correct) in customVocabulary) {
            // Replace whole word matches (with word boundaries)
            val pattern = Regex("\\b$wrong\\b", RegexOption.IGNORE_CASE)
            result = pattern.replace(result, correct)
        }

        return result
    }

    /**
     * Process text through the full pipeline.
     * Convenience method that applies all processing stages.
     *
     * @param rawText Raw transcription from Whisper
     * @return Fully processed text ready for output
     */
    fun process(rawText: String): String {
        if (rawText.isEmpty()) return ""

        // Stage 1: Remove hallucinations
        var text = filterHallucinations(rawText)
        if (text.isEmpty()) return ""

        // Stage 2: Apply custom vocabulary (personal corrections)
        text = applyCustomVocabulary(text)

        // Stage 3: Format structured data (emails, URLs)
        text = formatStructuredData(text)

        // Stage 4: Future - Apply punctuation commands
        // text = applyPunctuation(text)

        // Stage 5: Future - Fix capitalization
        // text = fixCapitalization(text)

        return text
    }

    /**
     * Process accumulated text at the end of a recording.
     * Intended to run after per-chunk filtering has already happened.
     */
    fun processFinal(rawText: String): String {
        if (rawText.isEmpty()) return ""

        // Remove timestamps and trim once at the end
        var text = spaceSentences(removeTimestamps(rawText).trim())
        if (text.isEmpty()) return ""

        // Apply custom vocabulary (personal corrections)
        text = applyCustomVocabulary(text)

        // Format structured data (emails, URLs)
        text = formatStructuredData(text)

        return text
    }

    private val boundaryContinuationWords = setOf(
        "a", "an", "and", "are", "as", "at", "because", "but", "for", "if",
        "in", "is", "it", "maybe", "of", "on", "or", "so", "that", "the",
        "then", "there", "these", "this", "those", "to", "we", "when", "while",
        "with", "you"
    )

    /**
     * Toggle smart formatting on/off at runtime.
     */
    fun setSmartFormattingEnabled(enabled: Boolean) {
        enableSmartFormatting = enabled
    }
}
