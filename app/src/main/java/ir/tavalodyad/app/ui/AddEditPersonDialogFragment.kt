package ir.tavalodyad.app.ui

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.NumberPicker
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.ImageView
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textfield.TextInputEditText
import ir.tavalodyad.app.R
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import ir.tavalodyad.app.data.Person
import ir.tavalodyad.app.data.Categories
import ir.tavalodyad.app.databinding.DialogDatePickerBinding
import ir.tavalodyad.app.databinding.DialogPersonBinding
import ir.tavalodyad.app.util.PersianCalendarUtils

class AddEditPersonDialogFragment : DialogFragment() {
    companion object {
        const val RESULT_KEY = "roozyad_person_saved"
        fun newInstance(person: Person?, types: List<String>) = AddEditPersonDialogFragment().apply {
            arguments = Bundle().apply {
                putLong("id", person?.id ?: 0L)
                if (person != null) {
                    putString("name", person.name); putInt("year", person.jYear)
                    putInt("month", person.jMonth); putInt("day", person.jDay)
                    putString("note", person.note); putString("category", person.category)
                    putString("occasion", person.occasion)
                }
                putStringArrayList("types", ArrayList(types))
            }
        }
    }

    private var captureDraft: (() -> Bundle)? = null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        captureDraft?.let { outState.putBundle("draft", it()) }
    }

    private data class Choice(val label: String, val detail: String, val icon: Int)
    private fun choose(title: String, choices: List<Choice>, selected: String, onChosen: (String) -> Unit) {
        val ctx = requireContext()
        fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(16), dp(4), dp(16), dp(8))
        }
        val scroll = ScrollView(ctx).apply { addView(list) }
        val dlg = MaterialAlertDialogBuilder(ctx).setTitle(title).setView(scroll).setNegativeButton("انصراف", null).create()
        choices.forEach { choice ->
            val checked = choice.label == selected
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                minimumHeight = dp(64)
                setBackgroundResource(if (checked) R.drawable.bg_icon_tile else R.drawable.bg_search)
                isClickable = true
                isFocusable = true
                isSelected = checked
                contentDescription = choice.label + if (checked) "، انتخاب شده" else ""
            }
            val icon = ImageView(ctx).apply {
                setImageResource(choice.icon)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(26), dp(26)))
            val labels = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(dp(14), 0, dp(8), 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            labels.addView(TextView(ctx).apply {
                text = choice.label; textSize = 16f
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            if (choice.detail.isNotEmpty()) labels.addView(TextView(ctx).apply {
                text = choice.detail; textSize = 12f
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            })
            row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
            if (checked) row.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_check)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(22), dp(22)))
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            row.setOnClickListener { dlg.dismiss(); onChosen(choice.label) }
        }
        dlg.show()
    }

    private fun transparent(dialog: AlertDialog) {
        val m = (20 * resources.displayMetrics.density).toInt()
        dialog.window?.setBackgroundDrawable(InsetDrawable(ColorDrawable(Color.TRANSPARENT), m))
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogPersonBinding.inflate(LayoutInflater.from(requireContext()))
        val args = requireArguments()
        val draft = savedInstanceState?.getBundle("draft") ?: args
        val id = args.getLong("id")
        val today = PersianCalendarUtils.getTodayJalali()
        var y = draft.getInt("year", today.first - 20)
        var m = draft.getInt("month", 1)
        var d = draft.getInt("day", 1)
        var occasion = draft.getString("occasion", "تولد")
        var category = draft.getString("category", "سایر")
        fun faDate() = PersianCalendarUtils.formatJalali(y, m, d)
        binding.dialogTitle.text = if (id == 0L) "افزودن مناسبت" else "ویرایش مشخصات"
        val options = (listOf("تولد", "سالگرد ازدواج", "سالگرد نامزدی", "سالگرد عقد", "سالگرد درگذشت") + args.getStringArrayList("types").orEmpty()).distinct()
        fun updateOccasion() {
            binding.occasion.text = occasion
            binding.occasion.setIconResource(OccasionAppearance.icon(occasion))
        }
        fun updateCategory() {
            binding.categoryButton.text = category
            binding.categoryButton.setIconResource(OccasionAppearance.categoryIcon(category))
        }
        updateOccasion()
        updateCategory()
        binding.occasion.setOnClickListener { button ->
            val keyboard = requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            keyboard.hideSoftInputFromWindow(button.windowToken, 0)
            val custom = "＋ مناسبت دلخواه"
            val choices = (options + occasion).distinct().map { Choice(it, OccasionAppearance.description(it), OccasionAppearance.icon(it)) } +
                Choice(custom, "عنوان اختصاصی خودتان را بسازید", R.drawable.ic_plus)
            choose("نوع مناسبت را انتخاب کنید", choices, occasion) { selected ->
                if (selected != custom) {
                    occasion = selected
                    updateOccasion()
                } else {
                    val ctx = requireContext()
                    val field = TextInputLayout(ctx).apply { hint = "نام مناسبت"; boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE }
                    val input = TextInputEditText(ctx).apply { setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_TEXT }
                    field.addView(input)
                    val wrap = LinearLayout(ctx).apply {
                        val pad = (20 * resources.displayMetrics.density).toInt()
                        setPadding(pad, pad, pad, 0)
                        addView(field, LinearLayout.LayoutParams(-1, -2))
                    }
                    val customDialog = MaterialAlertDialogBuilder(ctx).setTitle("مناسبت دلخواه").setView(wrap)
                        .setNegativeButton("انصراف", null).setPositiveButton("انتخاب", null).create()
                    customDialog.setOnShowListener {
                        customDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                            val value = input.text.toString().trim()
                            if (value.isBlank() || value == custom) field.error = "نام مناسبت را وارد کنید"
                            else { occasion = value; updateOccasion(); customDialog.dismiss() }
                        }
                    }
                    customDialog.show()
                }
            }
        }
        binding.categoryButton.setOnClickListener {
            val descriptions = mapOf("خانواده" to "اعضای خانواده", "بستگان" to "اقوام و خویشاوندان", "همکاران" to "محیط کار", "دوستان" to "دوستان و آشنایان", "سایر" to "دیگر ارتباط‌ها")
            val choices = (Categories.values + category).distinct().map { Choice(it, descriptions[it].orEmpty(), OccasionAppearance.categoryIcon(it)) }
            choose("دسته‌بندی ارتباط", choices, category) { category = it; updateCategory() }
        }
        binding.inputName.setText(draft.getString("name").orEmpty())
        binding.inputNote.setText(draft.getString("note").orEmpty())
        captureDraft = {
            Bundle().apply {
                putString("name", binding.inputName.text?.toString())
                putString("note", binding.inputNote.text?.toString())
                putInt("year", y); putInt("month", m); putInt("day", d)
                putString("occasion", occasion); putString("category", category)
            }
        }
        binding.dateText.text = faDate()

        binding.dateBox.setOnClickListener {
            val pb = DialogDatePickerBinding.inflate(LayoutInflater.from(requireContext()))
            val years = (today.first downTo today.first - 120).toList()
            pb.pickYear.apply {
                minValue = 0; maxValue = years.size - 1
                displayedValues = years.map { PersianCalendarUtils.toPersianDigits(it) }.toTypedArray()
                value = years.indexOf(y).coerceAtLeast(0); wrapSelectorWheel = false
            }
            pb.pickMonth.apply {
                minValue = 0; maxValue = 11
                displayedValues = PersianCalendarUtils.monthNames
                value = m - 1; wrapSelectorWheel = true
            }
            fun setDays(keep: Int) {
                val len = PersianCalendarUtils.jalaliMonthLength(years[pb.pickYear.value], pb.pickMonth.value + 1)
                pb.pickDay.displayedValues = null
                pb.pickDay.minValue = 1; pb.pickDay.maxValue = len
                pb.pickDay.displayedValues = (1..len).map { PersianCalendarUtils.toPersianDigits(it) }.toTypedArray()
                pb.pickDay.value = keep.coerceIn(1, len)
                pb.pickDay.wrapSelectorWheel = true
            }
            fun preview() {
                pb.pickPreview.text = PersianCalendarUtils.formatJalali(years[pb.pickYear.value], pb.pickMonth.value + 1, pb.pickDay.value)
            }
            setDays(d); preview()
            val change = NumberPicker.OnValueChangeListener { _, _, _ -> setDays(pb.pickDay.value); preview() }
            pb.pickYear.setOnValueChangedListener(change)
            pb.pickMonth.setOnValueChangedListener(change)
            pb.pickDay.setOnValueChangedListener { _, _, _ -> preview() }
            val dlg = AlertDialog.Builder(requireContext()).setView(pb.root).create()
            pb.pickOk.setOnClickListener {
                y = years[pb.pickYear.value]; m = pb.pickMonth.value + 1; d = pb.pickDay.value
                binding.dateText.text = faDate()
                dlg.dismiss()
            }
            transparent(dlg)
            dlg.show()
        }

        val dialog = AlertDialog.Builder(requireContext()).setView(binding.root).create()
        binding.btnCancel.setOnClickListener { dialog.dismiss() }
        binding.btnSave.setOnClickListener {
            val name = binding.inputName.text?.toString()?.trim().orEmpty()
            if (name.isEmpty()) {
                binding.formError.text = "نام را وارد کنید"
                binding.formError.visibility = android.view.View.VISIBLE
            } else {
                val result = captureDraft!!.invoke().apply {
                    putLong("id", id)
                    putString("name", name)
                    putString("note", binding.inputNote.text?.toString()?.trim()?.ifEmpty { null })
                }
                parentFragmentManager.setFragmentResult(RESULT_KEY, result)
                dialog.dismiss()
            }
        }
        transparent(dialog)
        return dialog
    }
}
