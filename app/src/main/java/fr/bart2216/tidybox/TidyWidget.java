package fr.bart2216.tidybox;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** Home-screen widget: three buttons that open a Tidybox tab directly. */
public class TidyWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) {
            RemoteViews rv = new RemoteViews(ctx.getPackageName(), R.layout.widget);
            rv.setOnClickPendingIntent(R.id.w_clean, open(ctx, "clean", 1));
            rv.setOnClickPendingIntent(R.id.w_convert, open(ctx, "convert", 2));
            rv.setOnClickPendingIntent(R.id.w_share, open(ctx, "share", 3));
            mgr.updateAppWidget(id, rv);
        }
    }

    private static PendingIntent open(Context ctx, String tab, int code) {
        Intent i = new Intent(ctx, MainActivity.class);
        i.setAction("fr.bart2216.tidybox.OPEN_TAB");
        i.putExtra("tab", tab);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(ctx, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
