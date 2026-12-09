package me.liviciana.launcher

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import me.liviciana.launcher.databinding.ItemAppBinding
import java.util.Locale

class DrawerAdapter(
    private val onClick: (String) -> Unit,
    private val onLongClick: (String) -> Unit
) : RecyclerView.Adapter<DrawerAdapter.ViewHolder>() {

    private val trLocale = Locale("tr")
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

    private fun applyFilter() {
        filteredApps = if (currentQuery.isEmpty()) {
            allApps
        } else {
            val qTr = currentQuery.lowercase(trLocale)
            val qRoot = currentQuery.lowercase(Locale.ROOT)
            allApps.filter { app ->
                app.label.lowercase(trLocale).contains(qTr) ||
                    app.label.lowercase(Locale.ROOT).contains(qRoot)
            }
        }
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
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
            binding.root.setOnLongClickListener {
                onLongClick(app.packageName)
                true
            }
        }
    }
}
