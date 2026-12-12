package social.hop.ui.files

import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/** The system's open dialogs (AWT FileDialog: the native one on macOS and Windows). */
object DesktopPickers {
    val MEDIA = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "mp4", "mov", "m4v", "webm")
    val DOCUMENTS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "txt", "md", "rtf", "csv")

    /** Files to send; [kinds] filters by extension (null: anything). */
    fun files(title: String, kinds: Set<String>?): List<File> {
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        dialog.isMultipleMode = true
        if (kinds != null) dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in kinds }
        dialog.isVisible = true
        return dialog.files.orEmpty().toList()
    }

    /** A folder to save into (macOS: the folder mode of its own dialog; elsewhere a Swing chooser). */
    fun folder(title: String): File? {
        if (System.getProperty("os.name").startsWith("Mac")) {
            System.setProperty("apple.awt.fileDialogForDirectories", "true")
            try {
                val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
                dialog.isVisible = true
                return dialog.files.orEmpty().firstOrNull()
            } finally {
                System.setProperty("apple.awt.fileDialogForDirectories", "false")
            }
        }
        val chooser = javax.swing.JFileChooser().apply { dialogTitle = title; fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY }
        return if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
    }
}
