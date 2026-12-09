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

class AppsAdapter(
    private val onClick: (String) -> Unit,
    private val onLongClick: (String, View) -> Unit
) : RecyclerView.Adapter<AppsAdapter.ViewHolder>() {

    private var items: List<AppInfo> = emptyList()

    fun submitList(apps: List<AppInfo>) {
        items = apps
        notifyDataSetChanged()
    }

    fun getPackages(): List<String> = items.map { it.packageName }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val context = parent.context
        val binding = ItemAppBinding.inflate(LayoutInflater.from(context), parent, false)
        val density = context.resources.displayMetrics.density
        binding.name.typeface = Fonts.title(context)
        binding.chipContainer.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ContextCompat.getColor(context, R.color.chip_home_bg))
            setStroke(
                (1f * density).toInt().coerceAtLeast(1),
                ContextCompat.getColor(context, R.color.chip_home_stroke)
            )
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
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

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
