package com.pge.emulator.ui

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pge.emulator.core.GamePackageManager
import com.pge.emulator.core.GameRecord
import com.pge.emulator.databinding.ActivityFileEditorBinding

/**
 * In-app editor restricted strictly to the whitelist of files declared in editable.txt.
 * Supports saving changes and restoring any file back to its original ZIP backup.
 */
class FileEditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFileEditorBinding
    private lateinit var packageManager: GamePackageManager
    private lateinit var game: GameRecord
    private var currentRelPath: String = ""
    private var lastSavedContent: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFileEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        packageManager = GamePackageManager(this)
        val gameId = intent.getStringExtra(EXTRA_GAME_ID)
        val loaded = gameId?.let { packageManager.getGame(it) }
        if (loaded == null || !loaded.allowPlayerEdit) {
            Toast.makeText(this, "此遊戲未開放可修改檔案。", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        game = loaded

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "修改檔案 — ${game.name}"
        binding.toolbar.setNavigationOnClickListener { handleBackNavigation() }

        val fileAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_dropdown_item_1line,
            game.editableFiles
        )
        binding.spinnerFiles.setAdapter(fileAdapter)
        binding.spinnerFiles.setOnItemClickListener { _, _, position, _ ->
            val target = game.editableFiles[position]
            if (target != currentRelPath) {
                confirmSwitchFile(target)
            }
        }

        binding.btnSave.setOnClickListener { saveCurrentFile() }
        binding.btnRestore.setOnClickListener { confirmRestoreOriginal() }

        loadFile(game.editableFiles.first())
    }

    private fun hasUnsavedChanges(): Boolean =
        binding.etContent.text.toString() != lastSavedContent

    private fun loadFile(relPath: String) {
        runCatching {
            val content = packageManager.readEditableFile(game.id, relPath)
            currentRelPath = relPath
            lastSavedContent = content
            binding.spinnerFiles.setText(relPath, false)
            binding.etContent.setText(content)
        }.onFailure { err ->
            Toast.makeText(this, "讀取失敗：${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun saveCurrentFile() {
        val text = binding.etContent.text.toString()
        runCatching {
            packageManager.writeEditableFile(game.id, currentRelPath, text)
            lastSavedContent = text
            Toast.makeText(this, "已儲存 $currentRelPath", Toast.LENGTH_SHORT).show()
        }.onFailure { err ->
            Toast.makeText(this, "儲存失敗：${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmRestoreOriginal() {
        MaterialAlertDialogBuilder(this)
            .setTitle("還原預設內容")
            .setMessage("確定要將「$currentRelPath」還原為 ZIP 匯入時的原始內容嗎？")
            .setPositiveButton("還原") { _, _ ->
                runCatching {
                    val original = packageManager.restoreEditableFile(game.id, currentRelPath)
                    lastSavedContent = original
                    binding.etContent.setText(original)
                    Toast.makeText(this, "已還原 $currentRelPath", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(this, "還原失敗：${err.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmSwitchFile(nextRelPath: String) {
        if (!hasUnsavedChanges()) {
            loadFile(nextRelPath)
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("尚未儲存變更")
            .setMessage("目前的檔案有尚未儲存的修改，是否捨棄並切換至 $nextRelPath？")
            .setPositiveButton("捨棄並切換") { _, _ -> loadFile(nextRelPath) }
            .setNegativeButton("留在目前檔案") { _, _ ->
                binding.spinnerFiles.setText(currentRelPath, false)
            }
            .show()
    }

    private fun handleBackNavigation() {
        if (!hasUnsavedChanges()) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("離開編輯器")
            .setMessage("您有尚未儲存的修改，確定要離開嗎？")
            .setPositiveButton("不儲存並離開") { _, _ -> finish() }
            .setNegativeButton("繼續編輯", null)
            .show()
    }

    companion object {
        const val EXTRA_GAME_ID = "extra_game_id"
    }
}
