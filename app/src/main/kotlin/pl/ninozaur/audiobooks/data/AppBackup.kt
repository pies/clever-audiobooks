package pl.ninozaur.audiobooks.data

import pl.ninozaur.audiobooks.library.Backup

import pl.ninozaur.audiobooks.Trail
import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.ParcelFileDescriptor
import pl.ninozaur.audiobooks.app

/**
 * Android's daily backup to the Google account (Auto Backup; what is in it: res/xml/backup_rules.xml and data_extraction_rules.xml).
 * Before the files are copied, the database's write-ahead log goes into the main file, so the
 * copy is whole.
 */
class AppBackup : BackupAgent() {
  override fun onFullBackup(data: FullBackupDataOutput) {
    runCatching {
      applicationContext.app.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    }.onFailure { Trail.w("AppBackup", "Can't checkpoint the database", it) }
    super.onFullBackup(data)
  }

  // Auto Backup only (fullBackupOnly in the manifest); the older key/value kind isn't used.
  override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) {}
  override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) {}
}
