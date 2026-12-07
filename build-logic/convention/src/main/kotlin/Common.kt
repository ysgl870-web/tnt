import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Common {
    fun getBuildVersionCode(): Int {
        val officialCode = System.getenv("TNT_VERSION_CODE")?.toIntOrNull()
        if (officialCode != null && officialCode > 0) return officialCode
        val versionCode = SimpleDateFormat("yyMMddHH", Locale.ENGLISH).format(Date())
        println("versionCode: $versionCode")
        return versionCode.toInt()
    }

    private fun getCurrentDate(): String {
        val sdf = SimpleDateFormat("MMddHHmm", Locale.getDefault())
        return sdf.format(Date())
    }


    private fun getShortGitRevision(): String {
        val command = "git rev-parse --short HEAD"
        val processBuilder = ProcessBuilder(*command.split(" ").toTypedArray())
        val process = processBuilder.start()

        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exitCode = process.waitFor()

        return if (exitCode == 0) {
            output.trim()
        } else {
            "no_commit"
        }
    }

    fun getBuildVersionName(): String {
        val officialName = System.getenv("TNT_VERSION_NAME")?.trim().orEmpty()
        if (officialName.isNotBlank()) return officialName
        return "${getShortGitRevision()}.${getCurrentDate()}"
    }
}

