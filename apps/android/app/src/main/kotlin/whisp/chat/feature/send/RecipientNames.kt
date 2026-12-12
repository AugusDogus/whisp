package whisp.chat.feature.send

import android.content.res.Resources
import whisp.chat.R

/** Who a whisp goes to, in the words both apps use. */
object RecipientNames {
    /** "maya", "maya and theo", "maya and 2 others". */
    fun text(resources: Resources, names: List<String>): String = when (names.size) {
        0 -> ""
        1 -> names[0]
        2 -> resources.getString(R.string.list_and, names[0], names[1])
        else -> resources.getQuantityString(R.plurals.recipients_and_others, names.size - 1, names[0], names.size - 1)
    }

    /** Every name: "maya", "maya and theo", "maya, theo and dave". */
    fun list(resources: Resources, names: List<String>): String = when (names.size) {
        0 -> ""
        1 -> names[0]
        else -> resources.getString(R.string.list_and, names.dropLast(1).joinToString(", "), names.last())
    }
}
