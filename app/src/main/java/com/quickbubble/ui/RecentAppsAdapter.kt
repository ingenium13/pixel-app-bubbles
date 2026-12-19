package com.quickbubble.ui

import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.quickbubble.R
import com.quickbubble.common.RecentAppItem

class RecentAppsAdapter(
    private val context: Context,
    private val onAppSelected: (RecentAppItem) -> Unit
) : RecyclerView.Adapter<RecentAppsAdapter.ViewHolder>() {

    private val items = mutableListOf<RecentAppItem>()
    private val iconCache = HashMap<String, Drawable?>()
    private val pm = context.packageManager
    private val launcherApps = context.getSystemService(LauncherApps::class.java)

    fun submitList(newItems: List<RecentAppItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_recent_app, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.bind(item, position)
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val iconView: ImageView = itemView.findViewById(R.id.app_icon)
        private val titleView: TextView = itemView.findViewById(R.id.app_label)
        private val subtitleView: TextView = itemView.findViewById(R.id.app_subtitle)
        private val badgeView: TextView = itemView.findViewById(R.id.profile_badge)

        fun bind(item: RecentAppItem, position: Int) {
            titleView.text = item.label
            subtitleView.text = if (position == 0) {
                context.getString(R.string.most_recent_subtitle, item.packageName)
            } else {
                item.packageName
            }

            if (item.userId != 0) {
                badgeView.visibility = View.VISIBLE
                badgeView.text = context.getString(R.string.profile_badge_format, item.userId)
            } else {
                badgeView.visibility = View.GONE
            }

            val icon = loadIcon(item)
            if (icon != null) {
                iconView.setImageDrawable(icon)
            } else {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_bubble_tile))
            }

            itemView.setOnClickListener { onAppSelected(item) }
        }
    }

    private fun loadIcon(item: RecentAppItem): Drawable? {
        val cacheKey = "${item.packageName}#${item.userId}"
        if (iconCache.containsKey(cacheKey)) {
            return iconCache[cacheKey]
        }

        val drawable: Drawable? = try {
            if (item.userId != 0 && launcherApps != null) {
                val userHandle = createUserHandle(item.userId)
                val activities = launcherApps.getActivityList(item.packageName, userHandle)
                if (activities.isNotEmpty()) {
                    activities[0].getBadgedIcon(0)
                } else {
                    pm.getApplicationIcon(item.packageName)
                }
            } else {
                pm.getApplicationIcon(item.packageName)
            }
        } catch (_: Throwable) {
            null
        }

        iconCache[cacheKey] = drawable
        return drawable
    }

    private fun createUserHandle(userId: Int): UserHandle {
        return try {
            val of = UserHandle::class.java.getDeclaredMethod("of", Int::class.javaPrimitiveType)
            of.invoke(null, userId) as UserHandle
        } catch (_: Throwable) {
            android.os.Process.myUserHandle()
        }
    }
}
