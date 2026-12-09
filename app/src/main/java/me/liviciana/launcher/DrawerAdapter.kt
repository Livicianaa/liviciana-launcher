package me.liviciana.launcher

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import me.liviciana.launcher.databinding.ItemAppBinding
import java.util.Locale

class DrawerAdapter(
    private val onClick: (String) -> Unit,
    private val onLongClick: (String, View) -> Unit
) : RecyclerView.Adapter<DrawerAdapter.ViewHolder>() {

    private val trLocale = Locale("tr", "TR")
    private var allApps: List<AppInfo> = emptyList()
    private var filteredApps: List<AppInfo> = emptyList()
    private var currentQuery: String = ""

    fun setApps(apps: List<AppInfo>) {
        allApps = apps
        applyFilter()
    }

    fun filter(query: String) {
        currentQuery = query.trim()
        applyFilter()
    }

    fun getItemAt(position: Int): AppInfo? = filteredApps.getOrNull(position)

    fun getSectionMap(): LinkedHashMap<String, Int> {
        val map = LinkedHashMap<String, Int>()
        for (i in filteredApps.indices) {
            val letter = sectionLetter(filteredApps[i].label)
            if (!map.containsKey(letter)) {
                map[letter] = i
            }
        }
        return map
    }

    private fun sectionLetter(label: String): String {
        val first = label.trim().firstOrNull() ?: return "#"
        return if (first.isLetter()) {
            first.toString().uppercase(trLocale)
        } else {
            "#"
        }
    }

    private fun applyFilter() {
        filteredApps = if (currentQuery.isEmpty()) {
            allApps
        } else {
            val qTr = currentQuery.lowercase(trLocale)
            val qRoot = currentQuery.lowercase(Locale.ROOT)
            allApps.filter { app ->
                val labelTr = app.label.lowercase(trLocale)
                val labelRoot = app.label.lowercase(Locale.ROOT)
                labelTr.contains(qTr) || labelRoot.contains(qRoot) || labelTr.contains(qRoot)
            }
        }
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val context = parent.context
        val binding = ItemAppBinding.inflate(LayoutInflater.from(context), parent, false)
        val density = context.resources.displayMetrics.density
        binding.name.typeface = Fonts.title(context)
        binding.chipContainer.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ContextCompat.getColor(context, R.color.chip_drawer_bg))
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * density
            setColor(Color.WHITE)
        }
        binding.root.background = RippleDrawable(ColorStateList.valueOf(0x18FFFFFF), null, mask)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(filteredApps[position])
    }

    override fun getItemCount(): Int = filteredApps.size

    inner class ViewHolder(private val binding: ItemAppBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(app: AppInfo) {
            binding.icon.setImageDrawable(app.icon)
            binding.name.text = app.label
            binding.root.setOnClickListener {
                onClick(app.packageName)
            }
            binding.root.setOnLongClickListener { view ->
                onLongClick(app.packageName, view)
                true
            }
        }
    }
}
