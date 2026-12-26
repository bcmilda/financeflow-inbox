package cz.financeflow.inbox

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import org.json.JSONObject
import java.util.concurrent.Executors

//  Widget nákupního seznamu na ploše (web v13.24).
//  • Klepnutí na řádek položku hned odškrtne a pošle vzkaz do FinanceFlow (users/{uid}/widget/akce).
//    Skutečný seznam změní web, jakmile ho otevřeš – do té doby widget ukazuje odškrtnuté.
//  • Bez signálu se odškrtnutí uloží v telefonu a odejde, až bude připojení.
//  • Obnovuje se sám asi po 30 minutách (méně Android nedovolí), klepnutím na ⟳ a po otevření appky.
class NakupWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        vykresli(ctx, ids)
        naPozadi(ctx)
    }

    override fun onDeleted(ctx: Context, ids: IntArray) {
        val n = Nastaveni(ctx)
        ids.forEach { n.widgetZapomen(it) }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            AKCE_ODSKRTNI -> {
                val id = intent.getStringExtra("polozka") ?: return
                Nastaveni(ctx).widgetOdskrtni(id, intent.getBooleanExtra("hotovo", true))
                vykresli(ctx)
                naPozadi(ctx)
            }
            AKCE_OBNOV -> {
                vykresli(ctx, stav = "Obnovuji…")
                naPozadi(ctx)
            }
            AKCE_DALSI -> {
                val wid = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
                val n = Nastaveni(ctx)
                n.widgetVyber(wid, NakupLogika.dalsi(n.widgetSeznamy(), n.widgetVybrany(wid)))
                vykresli(ctx, intArrayOf(wid))
            }
            else -> super.onReceive(ctx, intent)
        }
    }

    private fun naPozadi(ctx: Context) {
        val app = ctx.applicationContext
        val p = goAsync()
        VLAKNO.execute {
            try {
                if (!NakupSync.synchronizuj(app)) WidgetUloha.naplanuj(app)
                vykresli(app)
            } finally { p.finish() }
        }
    }

    companion object {
        private const val AKCE_ODSKRTNI = "cz.financeflow.inbox.ODSKRTNI"
        private const val AKCE_OBNOV = "cz.financeflow.inbox.OBNOV"
        private const val AKCE_DALSI = "cz.financeflow.inbox.DALSI"
        private const val URL_SEZNAM = "https://financeflow.cz/app?page=nakup"
        val VLAKNO = Executors.newSingleThreadExecutor()!!

        fun idcka(ctx: Context): IntArray =
            AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, NakupWidget::class.java))

        fun vykresli(ctx: Context, ids: IntArray = idcka(ctx), stav: String? = null) {
            if (ids.isEmpty()) return
            val mgr = AppWidgetManager.getInstance(ctx)
            ids.forEach { mgr.updateAppWidget(it, pohled(ctx, it, stav)) }
            mgr.notifyAppWidgetViewDataChanged(ids, R.id.w_seznam)
        }

        private fun akce(ctx: Context, wid: Int, co: String, menitelny: Boolean = false): PendingIntent {
            val i = Intent(ctx, NakupWidget::class.java).setAction(co)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, wid)
                .setData(Uri.parse("widget://$wid/$co"))
            //  Řádky doplňují do záměru id položky → šablona musí být měnitelná (Android 12+ to chce výslovně).
            val m = if (!menitelny) PendingIntent.FLAG_IMMUTABLE else if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            return PendingIntent.getBroadcast(ctx, wid, i, PendingIntent.FLAG_UPDATE_CURRENT or m)
        }

        private fun pohled(ctx: Context, wid: Int, stav: String?): RemoteViews {
            val n = Nastaveni(ctx)
            val rv = RemoteViews(ctx.packageName, R.layout.widget_nakup)
            val sez = n.widgetSeznamy()
            val s = NakupLogika.vybrany(sez, n.widgetVybrany(wid))
            rv.setTextViewText(R.id.w_nazev, s?.nazev ?: ctx.getString(R.string.widget_nazev))
            val ceka = n.widgetCekaji.length()
            rv.setTextViewText(R.id.w_stav, stav ?: when {
                n.widgetChyba.isNotEmpty() -> "⚠ " + n.widgetChyba
                ceka > 0 -> "Bez signálu · odešlu později ($ceka)"
                s == null -> ""
                s.zbyva == 0 && s.polozky.isNotEmpty() -> "Všechno v košíku ✓"
                else -> "Zbývá ${s.zbyva} z ${s.polozky.size}"
            })
            rv.setViewVisibility(R.id.w_dalsi, if (sez.size > 1) View.VISIBLE else View.GONE)
            rv.setTextViewText(R.id.w_prazdno, when {
                n.cilUid.isEmpty() -> "Telefon ještě není propojený.\nKlepni sem a otevři FinanceFlow Inbox."
                s == null -> "Seznam zatím nepřišel.\nOtevři FinanceFlow a pak tady klepni na ⟳."
                else -> "Seznam je prázdný."
            })
            rv.setRemoteAdapter(R.id.w_seznam, Intent(ctx, WidgetRadky::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, wid).setData(Uri.parse("widget://$wid")))
            rv.setEmptyView(R.id.w_seznam, R.id.w_prazdno)
            rv.setPendingIntentTemplate(R.id.w_seznam, akce(ctx, wid, AKCE_ODSKRTNI, true))
            rv.setOnClickPendingIntent(R.id.w_obnovit, akce(ctx, wid, AKCE_OBNOV))
            rv.setOnClickPendingIntent(R.id.w_dalsi, akce(ctx, wid, AKCE_DALSI))
            rv.setOnClickPendingIntent(R.id.w_hlavicka, PendingIntent.getActivity(ctx, 1,
                Intent(Intent.ACTION_VIEW, Uri.parse(URL_SEZNAM)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
            rv.setOnClickPendingIntent(R.id.w_prazdno, PendingIntent.getActivity(ctx, 2,
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
            return rv
        }
    }
}

//  Řádky seznamu pro plochu.
class WidgetRadky : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        Radky(applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))

    private class Radky(private val ctx: Context, private val wid: Int) : RemoteViewsFactory {
        private var polozky: List<Polozka> = emptyList()
        override fun onCreate() {}
        override fun onDestroy() {}
        override fun onDataSetChanged() {
            val n = Nastaveni(ctx)
            polozky = NakupLogika.vybrany(n.widgetSeznamy(), n.widgetVybrany(wid))?.polozky ?: emptyList()
        }
        override fun getCount() = polozky.size
        override fun getViewAt(i: Int): RemoteViews {
            val rv = RemoteViews(ctx.packageName, R.layout.widget_radek)
            val p = polozky.getOrNull(i) ?: return rv
            rv.setImageViewResource(R.id.r_box, if (p.hotovo) R.drawable.ic_hotovo else R.drawable.ic_prazdne)
            rv.setTextViewText(R.id.r_nazev, p.nazev)
            rv.setTextColor(R.id.r_nazev, Color.parseColor(if (p.hotovo) "#8B93AD" else "#E8EAF2"))
            rv.setInt(R.id.r_nazev, "setPaintFlags", Paint.ANTI_ALIAS_FLAG or (if (p.hotovo) Paint.STRIKE_THRU_TEXT_FLAG else 0))
            rv.setTextViewText(R.id.r_pocet, p.pocet)
            rv.setOnClickFillInIntent(R.id.r_radek, Intent().putExtra("polozka", p.id).putExtra("hotovo", !p.hotovo))
            return rv
        }
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 1
        override fun getItemId(i: Int) = polozky.getOrNull(i)?.id?.hashCode()?.toLong() ?: i.toLong()
        override fun hasStableIds() = true
    }
}

object NakupSync {
    /** Odešle čekající odškrtnutí a stáhne čerstvý výtah. false = zkusit znovu, až bude připojení. */
    @Synchronized
    fun synchronizuj(ctx: Context): Boolean {
        val n = Nastaveni(ctx)
        if (n.cilUid.isEmpty()) return true
        val fb = FirebaseRest(n, 8000)
        return try {
            n.widgetCekaji.let { c -> c.keys().asSequence().toList().forEach { id ->
                val a = c.getJSONObject(id)
                fb.posliOdskrtnuti(id, a)
                n.widgetOdeslano(id, a)
            } }
            val w = fb.nactiWidget()
            n.widgetUloz(w?.optJSONObject("nakup"), w?.optJSONObject("akce"))
            n.widgetChyba = ""
            true
        } catch (e: FirebaseRest.Chyba) {
            //  401/403: pravidla v13.24 nejsou nasazená, nebo byl telefon ve webu odpojen → opakování nepomůže
            if (e.kod == 401 || e.kod == 403) { n.widgetChyba = "Databáze odmítla (pravidla v13.24?)"; true } else false
        } catch (e: Exception) { false }
    }
}

//  Záloha pro chvíle bez signálu: Android spustí úlohu, jakmile je telefon zase online.
class WidgetUloha : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        NakupWidget.VLAKNO.execute {
            val ok = NakupSync.synchronizuj(applicationContext)
            NakupWidget.vykresli(applicationContext)
            jobFinished(p, !ok)
        }
        return true
    }
    override fun onStopJob(p: JobParameters) = true

    companion object {
        fun naplanuj(ctx: Context) {
            ctx.getSystemService(JobScheduler::class.java)?.schedule(
                JobInfo.Builder(1324, ComponentName(ctx, WidgetUloha::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
        }
    }
}
