package com.example.mytv

import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.net.HttpURLConnection
import java.net.URL

data class Channel(val name: String, val url: String, val group: String)

private const val UA =
    "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

class MainActivity : AppCompatActivity() {

    private lateinit var playerView: PlayerView
    private lateinit var player: ExoPlayer
    private lateinit var statusView: TextView
    private lateinit var adapter: ChannelAdapter

    private var all: List<Channel> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        playerView = findViewById(R.id.player)
        statusView = findViewById(R.id.status)

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .build()
        playerView.player = player
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(
                    this@MainActivity,
                    "Play hocche na: " + error.errorCodeName,
                    Toast.LENGTH_LONG
                ).show()
            }
        })

        adapter = ChannelAdapter { play(it) }
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        findViewById<Button>(R.id.btnAdd).setOnClickListener { showAddDialog() }
        findViewById<Button>(R.id.btnReload).setOnClickListener { loadAll() }
        findViewById<Button>(R.id.btnClear).setOnClickListener {
            prefs().edit().remove("urls").apply()
            all = emptyList()
            adapter.submit(all)
            statusView.text = "Sob playlist muche fela hoise"
        }
        findViewById<EditText>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = applyFilter(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        loadAll()
    }

    override fun onDestroy() {
        player.release()
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        player.pause()
    }

    private fun prefs() = getSharedPreferences("mytv", Context.MODE_PRIVATE)

    private fun savedUrls(): List<String> =
        prefs().getString("urls", "").orEmpty().split("\n").filter { it.isNotBlank() }

    private fun showAddDialog() {
        val input = EditText(this).apply {
            hint = "https://.../playlist.m3u8"
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("Playlist ba stream URL")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http")) {
                    val list = savedUrls().toMutableList()
                    if (!list.contains(url)) list.add(url)
                    prefs().edit().putString("urls", list.joinToString("\n")).apply()
                    loadAll()
                } else {
                    Toast.makeText(this, "URL http/https diye shuru hote hobe", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun loadAll() {
        val urls = savedUrls()
        if (urls.isEmpty()) {
            statusView.text = "Press + URL to add your playlist (m3u / m3u8)"
            return
        }
        statusView.text = "Loading..."
        Thread {
            val result = mutableListOf<Channel>()
            val info = StringBuilder()
            for (u in urls) info.append(fetch(u, result)).append(" ")
            runOnUiThread {
                all = result
                applyFilter(findViewById<EditText>(R.id.search).text.toString())
                statusView.text = "${result.size} channel. $info"
            }
        }.start()
    }

    /** Downloads one URL; adds channels to [out]; returns a short debug note. */
    private fun fetch(url: String, out: MutableList<Channel>): String {
        return try {
            var cur = url
            var text = ""
            var code = 0
            for (i in 0 until 6) {
                val c = URL(cur).openConnection() as HttpURLConnection
                c.setRequestProperty("User-Agent", UA)
                c.connectTimeout = 15000
                c.readTimeout = 30000
                c.instanceFollowRedirects = false
                code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: break
                    cur = URL(URL(cur), loc).toString()
                    continue
                }
                text = c.inputStream.bufferedReader().use { it.readText() }
                break
            }
            text = text.removePrefix("\uFEFF")
            when {
                text.contains("#EXTINF") -> {
                    val list = parseM3u(text)
                    out.addAll(list)
                    "[OK ${list.size}]"
                }
                text.contains("#EXT-X-") -> {
                    out.add(Channel(url.substringAfterLast('/').ifBlank { url }, url, "Direct"))
                    "[single stream]"
                }
                else -> "[HTTP $code, playlist e channel nai: " + text.take(60).replace("\n", " ") + "]"
            }
        } catch (e: Exception) {
            "[Error: " + (e.message ?: e.javaClass.simpleName) + "]"
        }
    }

    private fun parseM3u(text: String): List<Channel> {
        val out = mutableListOf<Channel>()
        var name: String? = null
        var group = ""
        val groupRe = Regex("group-title=\"([^\"]*)\"")
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("#EXTINF")) {
                name = line.substringAfterLast(",").trim()
                group = groupRe.find(line)?.groupValues?.get(1).orEmpty()
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                out.add(Channel(name?.takeIf { it.isNotBlank() } ?: line, line, group))
                name = null
                group = ""
            }
        }
        return out
    }

    private fun applyFilter(q: String) {
        val f = if (q.isBlank()) all else all.filter {
            it.name.contains(q, true) || it.group.contains(q, true)
        }
        adapter.submit(f)
    }

    private fun play(c: Channel) {
        player.setMediaItem(MediaItem.fromUri(c.url))
        player.prepare()
        player.playWhenReady = true
        statusView.text = "Playing: ${c.name}"
    }
}

class ChannelAdapter(private val onClick: (Channel) -> Unit) :
    RecyclerView.Adapter<ChannelAdapter.VH>() {

    private var items: List<Channel> = emptyList()

    fun submit(list: List<Channel>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.name)
        val group: TextView = v.findViewById(R.id.group)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]
        holder.name.text = c.name
        holder.group.text = c.group
        holder.group.visibility = if (c.group.isBlank()) View.GONE else View.VISIBLE
        holder.itemView.setOnClickListener { onClick(c) }
    }

    override fun getItemCount() = items.size
}
