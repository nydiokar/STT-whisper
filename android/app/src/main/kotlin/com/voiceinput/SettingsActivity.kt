package com.voiceinput

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import com.voiceinput.config.ConfigRepository
import com.voiceinput.config.PreferencesManager
import com.voiceinput.config.TranscriptionEngineType
import java.io.File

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

    private fun createSettingsLayout(): LinearLayout {
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val installedVersionName = packageInfo.versionName ?: "unknown"
        val installedVersionCode = packageInfo.longVersionCode

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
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

            // Engine selection (tap to switch; takes effect next time the
            // keyboard/service initializes).
            val prefs = PreferencesManager(this@SettingsActivity)
            val selectedEngine = prefs.transcriptionEngine
            val moonshineAvailable = File(
                ConfigRepository(this@SettingsActivity).getModelsDir(),
                com.voiceinput.core.TranscriptionEngineFactory.MOONSHINE_MODEL_DIR
            ).isDirectory
            addView(createCard(
                "🧠 Engine: ${engineDisplayName(selectedEngine)}",
                engineCardDescription(selectedEngine, moonshineAvailable)
            ) {
                val next = if (selectedEngine == TranscriptionEngineType.WHISPER) {
                    TranscriptionEngineType.MOONSHINE
                } else {
                    TranscriptionEngineType.WHISPER
                }
                prefs.transcriptionEngine = next
                // Rebuild the settings view to reflect the new selection.
                setContentView(createSettingsLayout())
            })

            // Current Settings Info
            val config = ConfigRepository(this@SettingsActivity).load()
            addView(createInfoCard(
                "⚙️ Current Settings",
                """
                Version: $installedVersionName ($installedVersionCode)
                Selected Engine: ${engineDisplayName(selectedEngine)}
                Language: ${config.transcription.language}
                Max Duration: Manual stop
                Sample Rate: ${config.audio.sampleRate} Hz
                VAD Threshold: ${config.audio.vadThreshold}
                Acceleration: APU/NNAPI + CPU fallback
                """.trimIndent()
            ))

            // Coming Soon
            addView(createInfoCard(
                "🚧 Coming Soon",
                """
                • Model selection (Tiny/Base/Small/Medium)
                • Multi-language support
                • Adjustable recording duration
                • VAD sensitivity settings
                • Custom prompts for accuracy
                • Streaming transcription
                """.trimIndent()
            ))

            // Spacer
            addView(android.view.View(this@SettingsActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            })

            // Footer
            addView(TextView(this@SettingsActivity).apply {
                text = "For developers: adb logcat -s VoiceInputIME"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.darker_gray))
            })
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

    private fun engineDisplayName(engine: TranscriptionEngineType): String = when (engine) {
        TranscriptionEngineType.WHISPER -> "Whisper Small INT8 (161 MB)"
        // Derived from the actual model dir so the label can't drift from what loads.
        TranscriptionEngineType.MOONSHINE -> com.voiceinput.core.TranscriptionEngineFactory.MOONSHINE_MODEL_DIR
            .removePrefix("moonshine-").split("-").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
            .let { "Moonshine $it" }
    }

    private fun engineCardDescription(
        engine: TranscriptionEngineType,
        moonshineAvailable: Boolean
    ): String {
        val tapHint = "Tap to switch. Applies next time the keyboard initializes."
        return when (engine) {
            TranscriptionEngineType.WHISPER ->
                "Currently using Whisper. $tapHint"
            TranscriptionEngineType.MOONSHINE ->
                if (moonshineAvailable) {
                    "Currently using Moonshine (faster). $tapHint"
                } else {
                    "Moonshine selected but model files are missing — will fall back to Whisper until installed. $tapHint"
                }
        }
    }

    private fun dpToPx(dp: Int): Int {
        val density = resources.displayMetrics.density
        return (dp * density).toInt()
    }
}
