package com.voiceinput

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import com.voiceinput.config.ConfigRepository
import com.voiceinput.config.PreferencesManager
import com.voiceinput.core.EngineModel
import com.voiceinput.core.EngineProvider
import com.voiceinput.core.TranscriptionEngineFactory
import java.util.Locale

/**
 * Settings Activity for Voice Input IME
 * 
 * This activity is launched from the IME settings in the system keyboard settings.
 * It allows users to configure the voice input behavior and access help.
 */
class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Set action bar title
        supportActionBar?.title = "Voice Input Settings"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        
        // Create UI
        val rootLayout = createSettingsLayout()
        setContentView(rootLayout)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun createSettingsLayout(): ScrollView {
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val installedVersionName = packageInfo.versionName ?: "unknown"
        val installedVersionCode = packageInfo.longVersionCode

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.white))
            val padding = dpToPx(16)
            setPadding(padding, padding, padding, padding)

            // Header
            addView(TextView(this@SettingsActivity).apply {
                text = "🎙️ Voice Input"
                textSize = 24f
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.black))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, 0, dpToPx(24))
                }
            })

            // Help Button Card
            addView(createCard(
                "📖 Help & Guide",
                "Learn how to use the voice keyboard, best practices, limits, and troubleshooting tips."
            ) {
                startActivity(Intent(this@SettingsActivity, HelpActivity::class.java))
            })

            val prefs = PreferencesManager(this@SettingsActivity)
            val repository = ConfigRepository(this@SettingsActivity)
            val config = repository.load()
            val language = config.transcription.language
            val provider = TranscriptionEngineFactory.provider(prefs.transcriptionEngine)
            val model = provider.modelFor(language, prefs.engineModel(provider.type))

            addView(createCard("🧠 Engine: ${provider.displayName}", engineStatus(provider, model, language)) {
                val providers = TranscriptionEngineFactory.providers
                choose("Speech engine", providers.map { it.displayName }, providers.indexOf(provider)) {
                    prefs.transcriptionEngine = providers[it].type
                }
            })

            // The language decides which models qualify, so a choice here can also change the model.
            val languages = provider.models.flatMap { it.languages }.distinct()
            addView(createCard("🌐 Language: ${languageName(language)}", "The language you speak. One at a time.") {
                choose("Language", languages.map(::languageName), languages.indexOf(language)) {
                    repository.updateLanguage(config, languages[it])
                }
            })

            if (provider.models.size > 1) {
                addView(createCard("📦 Model: ${model?.displayName ?: "none for this language"}", "Models of ${provider.displayName}.") {
                    choose("Model", provider.models.map { it.displayName }, provider.models.indexOf(model)) {
                        val picked = provider.models[it]
                        prefs.setEngineModel(provider.type, picked.id)
                        if (language !in picked.languages) repository.updateLanguage(config, picked.languages.first())
                    }
                })
            }

            if (provider.usesPersonalWords) {
                addView(createCard("✍️ Personal words", prefs.personalWords.ifEmpty { "Names and terms you often say, so they are spelled right." }) {
                    editPersonalWords(prefs)
                })
            }

            addView(createCard(
                "🎧 Keep recordings: ${if (prefs.keepRecordings) "ON" else "OFF"}",
                "Saves the audio and text of each dictation on this device to compare engines. Uses about 2 MB per minute."
            ) {
                prefs.keepRecordings = !prefs.keepRecordings
                setContentView(createSettingsLayout())
            })

            addView(createInfoCard(
                "⚙️ Current Settings",
                """
                Version: $installedVersionName ($installedVersionCode)
                Max Duration: Manual stop
                Sample Rate: ${config.audio.sampleRate} Hz
                """.trimIndent()
            ))

            // Footer
            addView(TextView(this@SettingsActivity).apply {
                text = "For developers: adb logcat -s VoiceInputIME"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.darker_gray))
            })
        }
        return ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
    }

    private fun createCard(title: String, description: String, onClick: () -> Unit): CardView {
        val card = CardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 0, dpToPx(16))
            }
            radius = dpToPx(8).toFloat()
            cardElevation = dpToPx(4).toFloat()
            setCardBackgroundColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.white))
            isClickable = true
            isFocusable = true
            // Get the selectable item background from theme attribute
            val typedValue = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, typedValue, true)
            foreground = ContextCompat.getDrawable(context, typedValue.resourceId)
            setOnClickListener { onClick() }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = dpToPx(16)
            setPadding(padding, padding, padding, padding)
        }

        content.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.black))
        })

        content.addView(TextView(this).apply {
            text = description
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.darker_gray))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(8)
            }
        })

        card.addView(content)
        return card
    }

    private fun createInfoCard(title: String, content: String): CardView {
        val card = CardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 0, dpToPx(16))
            }
            radius = dpToPx(8).toFloat()
            cardElevation = dpToPx(2).toFloat()
            setCardBackgroundColor(0xFFF5F5F5.toInt())
        }

        val cardContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = dpToPx(16)
            setPadding(padding, padding, padding, padding)
        }

        cardContent.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.black))
        })

        cardContent.addView(TextView(this).apply {
            text = content
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.darker_gray))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(8)
            }
        })

        card.addView(cardContent)
        return card
    }

    private fun engineStatus(provider: EngineProvider, model: EngineModel?, language: String): String = when {
        model == null -> "${provider.displayName} has no model for ${languageName(language)}; Whisper is used instead."
        !provider.isInstalled(this, model) -> "Model files are missing; Whisper is used until they are installed."
        else -> "${model.displayName}. Tap to change; applies the next time the keyboard opens."
    }

    private fun languageName(code: String): String =
        Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).ifEmpty { code }

    private fun editPersonalWords(prefs: PreferencesManager) {
        val input = EditText(this).apply {
            setText(prefs.personalWords)
            hint = "GitHub, Kubernetes, Nydiokar"
        }
        AlertDialog.Builder(this)
            .setTitle("Personal words")
            .setMessage("Separate them with commas. About 30 are used; the rarest count most.")
            .setView(FrameLayout(this).apply {
                setPadding(dpToPx(20), 0, dpToPx(20), 0)
                addView(input)
            })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                prefs.personalWords = input.text.toString()
                setContentView(createSettingsLayout())
            }
            .show()
    }

    private fun choose(title: String, options: List<String>, selected: Int, onChosen: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(options.toTypedArray(), selected) { dialog, index ->
                dialog.dismiss()
                onChosen(index)
                setContentView(createSettingsLayout())
            }
            .show()
    }

    private fun dpToPx(dp: Int): Int {
        val density = resources.displayMetrics.density
        return (dp * density).toInt()
    }
}
