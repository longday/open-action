package dev.konraditurbe.osmosis.ui.main

import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.ui.StatusPillView

internal class GalleryViews(activity: AppCompatActivity) {
    val grid: RecyclerView = activity.findViewById(R.id.grid)
    val chipPhotos: MaterialButton = activity.findViewById(R.id.btnFilterPhotos)
    val chipVideos: MaterialButton = activity.findViewById(R.id.btnFilterVideos)
    val chipFaved: MaterialButton = activity.findViewById(R.id.btnFilterFaved)
    val chipSelect: MaterialButton = activity.findViewById(R.id.btnSelect)
    val fabDelete: ExtendedFloatingActionButton = activity.findViewById(R.id.fabDelete)
}

internal class MainViews(activity: AppCompatActivity) {
    val root: LinearLayout = activity.findViewById(R.id.mainRoot)
    val gallery = GalleryViews(activity)
    val overallBar: ProgressBar = activity.findViewById(R.id.overallBar)
    val fileBar: ProgressBar = activity.findViewById(R.id.fileBar)
    val overallText: TextView = activity.findViewById(R.id.overallText)
    val fileText: TextView = activity.findViewById(R.id.fileText)
    val progressArea: View = activity.findViewById(R.id.progressArea)
    val cameraList: RecyclerView = activity.findViewById(R.id.cameraList)
    val selectorGroup: View = activity.findViewById(R.id.selectorGroup)
    val gridGroup: View = activity.findViewById(R.id.gridGroup)
    val selectorHint: TextView = activity.findViewById(R.id.selectorHint)
    val connectBar: LinearProgressIndicator = activity.findViewById(R.id.connectBar)
    val statusPill: StatusPillView = activity.findViewById(R.id.statusPill)
    val lockBanner: TextView = activity.findViewById(R.id.lockBanner)
    val rescan: View = activity.findViewById(R.id.btnRescan)
    val saveLogs: MaterialButton = activity.findViewById(R.id.btnSaveLogs)
    val autoImport: CheckBox = activity.findViewById(R.id.autoImportAction6)
    val fabDownload: ExtendedFloatingActionButton = activity.findViewById(R.id.fabDownload)
    val loadMoreSpinner: View = activity.findViewById(R.id.loadMoreSpinner)
}
