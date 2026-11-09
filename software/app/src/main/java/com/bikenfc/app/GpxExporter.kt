package com.bikenfc.app

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object GpxExporter {

    fun generateGpxXml(trip: TripRecord): String {
        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val startTimeIso = isoFormat.format(Date(trip.startTimeMs))
        val tripName = "Honda Beat Trip ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(trip.startTimeMs))}"

        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"Honda Beat Secure App\"\n")
        sb.append("  xmlns=\"http://www.topografix.com/GPX/1/1\"\n")
        sb.append("  xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n")
        sb.append("  xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd\">\n")
        sb.append("  <metadata>\n")
        sb.append("    <name>").append(escapeXml(tripName)).append("</name>\n")
        sb.append("    <time>").append(startTimeIso).append("</time>\n")
        sb.append("  </metadata>\n")
        sb.append("  <trk>\n")
        sb.append("    <name>").append(escapeXml(tripName)).append("</name>\n")
        sb.append("    <type>MOTORCYCLING</type>\n")
        sb.append("    <trkseg>\n")

        for (pt in trip.points) {
            val ptTimeIso = isoFormat.format(Date(pt.timestampMs))
            sb.append("      <trkpt lat=\"").append(pt.latitude).append("\" lon=\"").append(pt.longitude).append("\">\n")
            sb.append("        <ele>").append(pt.altitude).append("</ele>\n")
            sb.append("        <time>").append(ptTimeIso).append("</time>\n")
            sb.append("      </trkpt>\n")
        }

        sb.append("    </trkseg>\n")
        sb.append("  </trk>\n")
        sb.append("</gpx>\n")

        return sb.toString()
    }

    fun shareGpxFile(context: Context, trip: TripRecord) {
        val gpxXml = generateGpxXml(trip)
        val fileName = "honda_beat_trip_${trip.startTimeMs}.gpx"
        val gpxFile = File(context.cacheDir, fileName)
        gpxFile.writeText(gpxXml, Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            gpxFile
        )

        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Honda Beat Trip GPX")
            putExtra(Intent.EXTRA_TEXT, "Here is my recorded motorcycle trip GPX file.")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        val chooser = Intent.createChooser(intent, "Share GPX Trip File")
        context.startActivity(chooser)
    }

    private fun escapeXml(input: String): String {
        return input.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }
}
