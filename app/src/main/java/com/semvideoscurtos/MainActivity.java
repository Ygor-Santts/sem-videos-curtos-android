package com.semvideoscurtos;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

public class MainActivity extends Activity {

    private TextView status;
    private Button enableButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int pad = dp(24);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, dp(48), pad, pad);

        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);

        status = new TextView(this);
        status.setTextSize(18);
        status.setPadding(0, dp(16), 0, dp(16));
        col.addView(status);

        enableButton = new Button(this);
        enableButton.setText("Ativar o bloqueio");
        enableButton.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        col.addView(enableButton);

        SharedPreferences prefs = getSharedPreferences(BlockerService.PREFS, MODE_PRIVATE);
        Switch allowLinks = new Switch(this);
        allowLinks.setText("Permitir assistir um vídeo aberto por link (sem rolar para o próximo)");
        allowLinks.setTextSize(16);
        allowLinks.setPadding(0, dp(24), 0, dp(8));
        allowLinks.setChecked(prefs.getBoolean(BlockerService.PREF_ALLOW_LINKS, true));
        allowLinks.setOnCheckedChangeListener((b, checked) ->
                prefs.edit().putBoolean(BlockerService.PREF_ALLOW_LINKS, checked).apply());
        col.addView(allowLinks);

        TextView info = new TextView(this);
        info.setTextSize(15);
        info.setPadding(0, dp(16), 0, 0);
        info.setText(
                "O que é bloqueado:\n\n" +
                "• YouTube: Shorts (aba, miniaturas, prateleiras).\n" +
                "• Instagram: Reels (aba e feed).\n" +
                "• TikTok e Kwai: o feed. Abrir o app pela tela inicial volta para a tela inicial.\n" +
                "• Navegadores (Chrome, Brave, Edge, Samsung, Firefox, Opera): feeds de Shorts, Reels e TikTok.\n\n" +
                "Se alguém te mandar um link (WhatsApp, por exemplo), você assiste aquele vídeo. " +
                "Ao tentar rolar para o próximo, o vídeo é fechado.\n\n" +
                "Nenhum dado sai do seu celular.\n\n" +
                "Se o botão de ativar aparecer bloqueado (\"configuração restrita\"): abra Configurações > Apps > " +
                "Sem Vídeos Curtos > menu ⋮ > \"Permitir configurações restritas\" e tente de novo.");
        col.addView(info);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(col);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean on = isServiceEnabled();
        status.setText(on ? "✅ Bloqueio ativo" : "⚠️ Bloqueio desligado");
        status.setTextColor(on ? Color.rgb(46, 125, 50) : Color.rgb(198, 40, 40));
        enableButton.setText(on ? "Abrir configurações de acessibilidade" : "Ativar o bloqueio");
    }

    private boolean isServiceEnabled() {
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(enabled)) return false;
        String me = getPackageName() + "/" + BlockerService.class.getName();
        String meShort = getPackageName() + "/." + BlockerService.class.getSimpleName();
        for (String s : enabled.split(":")) {
            if (s.equalsIgnoreCase(me) || s.equalsIgnoreCase(meShort)) return true;
        }
        return false;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
