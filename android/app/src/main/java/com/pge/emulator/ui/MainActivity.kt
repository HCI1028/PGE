package com.pge.emulator.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pge.emulator.core.GamePackageManager
import com.pge.emulator.core.GameRecord
import com.pge.emulator.core.PyPiPackageInstaller
import com.pge.emulator.databinding.ActivityMainBinding
import com.pge.emulator.player.GamePlayerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var packageManager: GamePackageManager
    private lateinit var pypiInstaller: PyPiPackageInstaller
    private lateinit var adapter: GameAdapter

    private val pickZipLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importZipArchive(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        packageManager = GamePackageManager(this)
        pypiInstaller = PyPiPackageInstaller()

        setSupportActionBar(binding.toolbar)

        adapter = GameAdapter(
            onPlayClick = { game -> launchGame(game) },
            onInstallPackagesClick = { game -> installGamePackages(game, launchAfter = false) },
            onEditFilesClick = { game -> openEditableFiles(game) },
            onMoreClick = { game, anchor -> showGameMoreMenu(game, anchor) }
        )

        binding.recyclerGames.layoutManager = LinearLayoutManager(this)
        binding.recyclerGames.adapter = adapter

        binding.fabImport.setOnClickListener {
            pickZipLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        }

        refreshGameList()
    }

    override fun onResume() {
        super.onResume()
        refreshGameList()
    }

    private fun refreshGameList() {
        val games = packageManager.listGames()
        adapter.submitList(games)
        binding.emptyState.visibility = if (games.isEmpty()) View.VISIBLE else View.GONE
        binding.recyclerGames.visibility = if (games.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun importZipArchive(uri: Uri) {
        val progressDialog = MaterialAlertDialogBuilder(this)
            .setTitle("匯入遊戲 ZIP 中")
            .setMessage("正在解壓縮並驗證 main.txt / packages.txt / editable.txt ...")
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { packageManager.importGameZip(uri) }
            }
            progressDialog.dismiss()

            result.onSuccess { record ->
                refreshGameList()
                val msg = buildString {
                    appendLine("已成功匯入「${record.name}」！")
                    appendLine("• 主程式：${record.entryScript}")
                    appendLine("• 宣告套件數：${record.packages.size}")
                    appendLine(
                        if (record.allowPlayerEdit) {
                            "• 開放修改檔案數：${record.editableFiles.size}"
                        } else {
                            "• 開放修改檔案：無（未提供 editable.txt）"
                        }
                    )
                }

                val builder = MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("匯入成功")
                    .setMessage(msg)

                if (!record.packagesReady) {
                    builder
                        .setPositiveButton("立即安裝套件") { _, _ ->
                            installGamePackages(record, launchAfter = false)
                        }
                        .setNegativeButton("稍後", null)
                } else {
                    builder
                        .setPositiveButton("立即遊玩") { _, _ -> launchGame(record) }
                        .setNegativeButton("關閉", null)
                }
                builder.show()
            }.onFailure { err ->
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("匯入失敗")
                    .setMessage(err.message ?: "無法讀取 ZIP 檔案。")
                    .setPositiveButton("確定", null)
                    .show()
            }
        }
    }

    private fun installGamePackages(game: GameRecord, launchAfter: Boolean) {
        val logLines = StringBuilder("準備安裝 ${game.name} 所需套件...\n")
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("套件安裝器 (PyPI)")
            .setMessage(logLines.toString())
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            val siteDir = packageManager.getGameSitePackagesDir(game.id)
            val result = runCatching {
                pypiInstaller.installPackages(game.packages, siteDir) { status ->
                    runOnUiThread {
                        logLines.appendLine(status)
                        dialog.setMessage(logLines.toString())
                    }
                }
            }
            dialog.dismiss()

            result.onSuccess { summary ->
                val updated = game.copy(
                    installedPackages = (game.installedPackages + summary.installedPurePython).distinct()
                )
                packageManager.saveGameRecord(updated)
                refreshGameList()

                if (launchAfter) {
                    startGameActivity(updated)
                } else {
                    val msg = buildString {
                        appendLine("套件安裝完成！")
                        if (summary.installedPurePython.isNotEmpty()) {
                            appendLine("• 新安裝純 Python 套件：${summary.installedPurePython.joinToString(", ")}")
                        }
                        if (summary.skippedPrebundled.isNotEmpty()) {
                            appendLine("• 已內建於 APK：${summary.skippedPrebundled.joinToString(", ")}")
                        }
                    }
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("安裝完成")
                        .setMessage(msg)
                        .setPositiveButton("開始遊戲") { _, _ -> startGameActivity(updated) }
                        .setNegativeButton("關閉", null)
                        .show()
                }
            }.onFailure { err ->
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("套件安裝失敗")
                    .setMessage(err.message ?: "下載或安裝套件時發生錯誤。")
                    .setPositiveButton("確定", null)
                    .show()
            }
        }
    }

    private fun launchGame(game: GameRecord) {
        if (!game.packagesReady) {
            MaterialAlertDialogBuilder(this)
                .setTitle("尚未安裝所需套件")
                .setMessage("「${game.name}」的 packages.txt 包含尚未安裝的純 Python 套件。是否現在從 PyPI 下載並啟動？")
                .setPositiveButton("安裝並啟動") { _, _ ->
                    installGamePackages(game, launchAfter = true)
                }
                .setNeutralButton("略過並直接啟動") { _, _ ->
                    startGameActivity(game)
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        startGameActivity(game)
    }

    private fun startGameActivity(game: GameRecord) {
        runCatching {
            packageManager.prepareLaunchConfig(game)
            val intent = Intent(this, GamePlayerActivity::class.java).apply {
                putExtra(GamePlayerActivity.EXTRA_GAME_ID, game.id)
                putExtra(GamePlayerActivity.EXTRA_GAME_NAME, game.name)
                putExtra(GamePlayerActivity.EXTRA_ORIENTATION, game.orientation)
            }
            startActivity(intent)
        }.onFailure { err ->
            Toast.makeText(this, "無法啟動遊戲：${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openEditableFiles(game: GameRecord) {
        if (!game.allowPlayerEdit) return
        val intent = Intent(this, FileEditorActivity::class.java).apply {
            putExtra(FileEditorActivity.EXTRA_GAME_ID, game.id)
        }
        startActivity(intent)
    }

    private fun showGameMoreMenu(game: GameRecord, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "切換螢幕方向（目前：${if (game.orientation == GameRecord.ORIENTATION_PORTRAIT) "直向" else "橫向"}）")
        popup.menu.add(0, 2, 1, "查看上次執行日誌 / 錯誤報告")
        popup.menu.add(0, 3, 2, "刪除遊戲")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    val nextOri = if (game.orientation == GameRecord.ORIENTATION_LANDSCAPE) {
                        GameRecord.ORIENTATION_PORTRAIT
                    } else {
                        GameRecord.ORIENTATION_LANDSCAPE
                    }
                    packageManager.saveGameRecord(game.copy(orientation = nextOri))
                    refreshGameList()
                    true
                }
                2 -> {
                    val logText = packageManager.readLastLog(game.id) ?: "尚未有執行紀錄。"
                    AlertDialog.Builder(this)
                        .setTitle("執行日誌 — ${game.name}")
                        .setMessage(logText)
                        .setPositiveButton("關閉", null)
                        .show()
                    true
                }
                3 -> {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("刪除遊戲")
                        .setMessage("確定要刪除「${game.name}」與其獨立套件及修改紀錄嗎？")
                        .setPositiveButton("刪除") { _, _ ->
                            packageManager.deleteGame(game.id)
                            refreshGameList()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }
}
