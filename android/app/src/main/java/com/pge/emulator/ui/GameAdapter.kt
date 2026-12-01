package com.pge.emulator.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.pge.emulator.core.GameRecord
import com.pge.emulator.databinding.ItemGameCardBinding

class GameAdapter(
    private val onPlayClick: (GameRecord) -> Unit,
    private val onInstallPackagesClick: (GameRecord) -> Unit,
    private val onEditFilesClick: (GameRecord) -> Unit,
    private val onMoreClick: (GameRecord, View) -> Unit
) : RecyclerView.Adapter<GameAdapter.GameViewHolder>() {

    private var items: List<GameRecord> = emptyList()

    fun submitList(newItems: List<GameRecord>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GameViewHolder {
        val binding = ItemGameCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return GameViewHolder(binding)
    }

    override fun onBindViewHolder(holder: GameViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class GameViewHolder(
        private val binding: ItemGameCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(game: GameRecord) {
            binding.tvGameName.text = game.name
            binding.tvEntryPath.text = "主程式：${game.entryScript}  •  方向：${
                if (game.orientation == GameRecord.ORIENTATION_PORTRAIT) "直向" else "橫向"
            }"

            val pkgSummary = when {
                game.packages.isEmpty() -> "套件：僅使用內建套件（pygame / numpy / pillow）"
                game.packagesReady -> "套件：${game.packages.joinToString(", ") { it.name }}（已就緒）"
                else -> "套件：${game.packages.joinToString(", ") { it.name }}（待安裝純 Python 套件）"
            }
            binding.tvPackagesInfo.text = pkgSummary

            if (game.allowPlayerEdit) {
                binding.tvEditableInfo.text = "可修改檔案（${game.editableFiles.size} 個）：${
                    game.editableFiles.take(3).joinToString(", ")
                }${if (game.editableFiles.size > 3) " ..." else ""}"
                binding.btnEditFiles.visibility = View.VISIBLE
            } else {
                binding.tvEditableInfo.text = "可修改檔案：未開放（無 editable.txt）"
                binding.btnEditFiles.visibility = View.GONE
            }

            binding.btnInstallPackages.visibility =
                if (game.hasExternalPackages) View.VISIBLE else View.GONE
            binding.btnInstallPackages.text =
                if (game.packagesReady) "重裝套件" else "安裝套件"

            binding.btnPlay.setOnClickListener { onPlayClick(game) }
            binding.btnInstallPackages.setOnClickListener { onInstallPackagesClick(game) }
            binding.btnEditFiles.setOnClickListener { onEditFilesClick(game) }
            binding.btnMore.setOnClickListener { onMoreClick(game, it) }
        }
    }
}
