package com.doubao.live

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.content.getSystemService
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.doubao.live.databinding.FragmentLiveBinding
import com.doubao.live.databinding.ItemRoomBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class LiveFragment : Fragment(), Reselectable {

    private var _b: FragmentLiveBinding? = null
    private val b get() = _b!!

    private val adapter = RoomAdapter { m -> PlayerActivity.start(requireContext(), m.id) }
    private var category = "all"
    private var query = ""
    private var loading: Job? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentLiveBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.categories.chips.setupCategories(category) { category = it; reload() }

        val grid = GridLayoutManager(requireContext(), spanCount())
        b.list.layoutManager = grid
        b.list.adapter = adapter
        b.refresh.setOnRefreshListener { reload() }
        b.search.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                query = v.text.toString().trim()
                requireContext().getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(v.windowToken, 0)
                reload()
                true
            } else false
        }
        reload()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        (b.list.layoutManager as GridLayoutManager).spanCount = spanCount()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        loading?.cancel()
        _b = null
    }

    override fun onReselect() {
        b.list.scrollToPosition(0)
        reload()
    }

    private fun spanCount() = (resources.configuration.screenWidthDp / 190).coerceIn(2, 6)

    private fun reload() {
        loading?.cancel()
        b.empty.visibility = View.GONE
        b.refresh.isRefreshing = true
        loading = viewLifecycleOwner.lifecycleScope.launch {
            try {
                // 跨零点的比赛可能记在昨天，所以取昨天到今天
                val all = Api.matches(Times.day(-1), Times.today()).items
                val q = query.lowercase()
                val live = all.filter { it.status == 1 && it.inCategory(category) }
                    .filter { q.isEmpty() || "${it.league} ${it.home} ${it.away}".lowercase().contains(q) }
                    .sortedWith(compareByDescending<Match> { it.important }.thenBy { it.matchTime })
                adapter.submit(live)
                b.liveCount.text = if (live.isNotEmpty()) "${live.size} 场直播" else ""
                if (live.isEmpty()) {
                    b.empty.text = if (query.isNotEmpty()) "没有找到相关直播" else "当前暂无直播\n可以去「赛程」看看接下来的比赛"
                    b.empty.visibility = View.VISIBLE
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                adapter.submit(emptyList())
                b.empty.text = "加载失败：${e.message}\n下拉重试"
                b.empty.visibility = View.VISIBLE
            } finally {
                _b?.refresh?.isRefreshing = false
            }
        }
    }
}

class RoomAdapter(private val onClick: (Match) -> Unit) : RecyclerView.Adapter<RoomAdapter.VH>() {
    private var items: List<Match> = emptyList()

    fun submit(list: List<Match>) {
        items = list
        notifyDataSetChanged()
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemRoomBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val m = items[position]
        with(holder.b) {
            title.text = "${m.home} vs ${m.away}"
            anchor.text = Times.format(m.matchTime, "HH:mm") + " 开赛"
            league.text = m.league.ifEmpty { "直播" }
            badge.text = "● LIVE"
            score.text = m.scoreText
            popularity.text = m.progress.ifEmpty { "进行中" }
            homeLogo.load(m.homeLogo) { crossfade(true) }
            awayLogo.load(m.awayLogo) { crossfade(true) }
            root.setOnClickListener { onClick(m) }
            root.focusZoom()
        }
    }

    class VH(val b: ItemRoomBinding) : RecyclerView.ViewHolder(b.root)
}
