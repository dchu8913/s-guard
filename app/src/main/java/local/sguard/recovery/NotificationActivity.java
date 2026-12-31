package local.sguard.recovery;

import android.app.Activity;
import android.app.NotificationManager;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** All data stays on this phone; the shell supplies system entries and original restoration. */
public final class NotificationActivity extends Activity {
    private final Handler handler=new Handler();
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private LinearLayout list;
    private TextView status;
    private EditText search;
    private ScrollView scroll;
    private JSONObject snapshot=new JSONObject();
    private List<JSONObject> rows=new ArrayList<>();
    private boolean busy, refreshing, visible;
    private int filter;
    private String connection="正在连接系统通知…";
    private Ui ui;
    private int dp(int x) { return ui.dp(x); }
    private final Runnable periodic=new Runnable() {
        public void run() { if(visible) { refresh(); handler.postDelayed(this,8000); } }
    };
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ui=new Ui(this);
        GuardConfig.publish(this);
        if(GuardConfig.needed(this)) startForegroundService(new Intent(this,RecoveryService.class));
        NotificationGateService.ensureBound(this);
        LinearLayout body=new LinearLayout(this); body.setOrientation(1);
        body.setPadding(dp(18),dp(18),dp(18),dp(18)); body.setBackgroundColor(ui.bg);
        body.addView(ui.header("通知管理","S-Guard 0.8.0 · 常驻通知隐藏"));
        LinearLayout statusCard=ui.card();
        status=ui.text(connection,14,ui.text); statusCard.addView(status);
        statusCard.addView(ui.buttonRow(
                ui.button("刷新",true,this::refresh),
                ui.button("守护设置",false,()->startActivity(new Intent(this,MainActivity.class).putExtra("show_guard_controls",true))),
                ui.button("通知授权",false,()->startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)))));
        body.addView(statusCard);
        search=new EditText(this); search.setSingleLine(true); search.setTextSize(15);
        search.setTextColor(ui.text); search.setHintTextColor(ui.muted);
        search.setHint("搜索应用、通知标题或内容");
        search.setPadding(dp(14),dp(12),dp(14),dp(12));
        search.setBackground(ui.rounded(ui.card,ui.border,12));
        LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,-2); sp.topMargin=dp(12);
        search.setLayoutParams(sp); body.addView(search);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) { render(); }
            public void afterTextChanged(Editable s) {}
        });
        RadioGroup tabs=new RadioGroup(this); tabs.setOrientation(0);
        String[] labels={"全部","显示中","已隐藏"};
        for(int i=0;i<labels.length;i++) {
            RadioButton b=new RadioButton(this); b.setId(100+i); b.setText(labels[i]);
            b.setTextColor(ui.text); b.setTextSize(15); tabs.addView(b);
        }
        tabs.check(100); tabs.setOnCheckedChangeListener((g,id)->{filter=id-100;render();});
        tabs.setPadding(0,dp(8),0,dp(4)); body.addView(tabs);
        list=new LinearLayout(this); list.setOrientation(1);
        scroll=new ScrollView(this); scroll.setFillViewport(false); scroll.addView(list);
        body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        body.addView(ui.muted("点击隐藏后，同一条通知再次出现会自动隐藏。取消隐藏会恢复仍有效的原通知；已结束的通知只移除规则。",12));
        body.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars());
            body.setPadding(dp(18)+bars.left,dp(18)+bars.top,dp(18)+bars.right,dp(18)+bars.bottom); return insets;
        });
        setContentView(body);
    }
    private TextView text(String s,int size) {
        TextView v=ui.text(s,size,ui.text);
        v.setPadding(0,dp(3),0,dp(3)); return v;
    }
    private void button(LinearLayout into,String label,Runnable action) {
        Button b=ui.button(label,false,action); b.setTextSize(14);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);
        if(into.getChildCount()>0) p.leftMargin=dp(10);
        into.addView(b,p);
    }
    private boolean access() { return getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(new ComponentName(this,NotificationGateService.class)); }
    private void refresh() {
        if(busy || refreshing || isFinishing()) return;
        refreshing=true; updateStatus();
        worker.execute(()->{
            JSONObject result; String note; int imported=0;
            try {
                result=NotificationShell.run(this,"snapshot",null);
                JSONArray hidden=result.optJSONArray("snoozed");
                if(hidden!=null) imported=NotificationStore.importSnoozedOnce(this,hidden);
                note="完整系统列表 · "+(NotificationGateService.connected()?"实时守护已连接":"实时守护正在连接");
            } catch(Exception e) {
                result=NotificationGateService.localSnapshot(this);
                note="系统通道暂不可用，当前为普通通知列表；恢复系统通知需要无线调试";
            }
            JSONObject snap=result; String message=note; int importedCount=imported;
            List<JSONObject> entries=NotificationStore.rows(this,snap);
            handler.post(()->{
                if(isDestroyed()) return;
                snapshot=snap; rows=entries; connection=message; refreshing=false; render();
                if(importedCount>0) Toast.makeText(this,"已接管 "+importedCount+" 条原有隐藏通知",Toast.LENGTH_LONG).show();
            });
        });
    }
    private boolean isHidden(JSONObject n) { return n.optBoolean("snoozed") || NotificationStore.hidden(this,n); }
    private void updateStatus() {
        int hidden=0; for(JSONObject n:rows) if(isHidden(n)) hidden++;
        status.setText((busy?"处理中…\n":"")+connection+"\n显示中 "+(rows.size()-hidden)+" · 已隐藏 "+hidden
                +(access()?"":"\n请开启 S-Guard 的通知使用权，以便持续自动隐藏"));
    }
    private void render() {
        if(list==null) return;
        int y=scroll.getScrollY(); list.removeAllViews(); updateStatus();
        String query=search.getText().toString().trim().toLowerCase(Locale.ROOT);
        int shown=0;
        for(JSONObject n:rows) {
            boolean hidden=isHidden(n);
            if(filter==1 && hidden || filter==2 && !hidden) continue;
            String title=n.optString("title"), detail=n.optString("text");
            String label=n.optString("label",n.optString("pkg"));
            if(!query.isEmpty() && !(label+" "+n.optString("pkg")+" "+title+" "+detail).toLowerCase(Locale.ROOT).contains(query)) continue;
            shown++;
            LinearLayout card=new LinearLayout(this); card.setOrientation(1); card.setPadding(dp(14),dp(12),dp(14),dp(12));
            card.setBackground(ui.rounded(ui.card,ui.border,16));
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2); p.bottomMargin=dp(10); list.addView(card,p);
            String state=hidden?"已隐藏":"显示中";
            if(hidden && !n.optBoolean("snoozed") && n.optBoolean("present",true)) state="隐藏待生效";
            LinearLayout appRow=new LinearLayout(this); appRow.setOrientation(0);
            appRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            TextView app=text(label,14); app.setTypeface(null,Typeface.BOLD);
            appRow.addView(app,new LinearLayout.LayoutParams(0,-2,1));
            TextView stateBadge=ui.badge(state);
            ui.setBadge(stateBadge,state,hidden?0:1);
            appRow.addView(stateBadge);
            card.addView(appRow);
            TextView heading=text(title.isEmpty()?"（无标题通知）":title,17); heading.setTypeface(null,Typeface.BOLD); card.addView(heading);
            if(!detail.isEmpty()) { TextView content=text(detail,14); content.setTextColor(ui.muted); content.setMaxLines(5); card.addView(content); }
            String kind=(n.optInt("uid")==1000?"系统通知 · ":"")+(n.optBoolean("ongoing")?"常驻 · ":"")
                    +(!n.optBoolean("clearable",true)?"不可划掉 · ":"")+(n.optBoolean("summary")?"通知组 · ":"");
            String time=new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(new Date(n.optLong("time")));
            TextView meta=text(kind+time,12); meta.setTextColor(ui.muted); card.addView(meta);
            if(!n.optBoolean("present",true)) card.addView(ui.muted("原通知当前未出现；规则会在它再次出现时生效",12));
            LinearLayout buttons=new LinearLayout(this);
            button(buttons,hidden?(n.optBoolean("summary")?"取消隐藏本组":"取消隐藏"):(n.optBoolean("summary")?"隐藏本组":"隐藏"),()->change(n,hidden));
            button(buttons,"详情",()->new AlertDialog.Builder(this).setTitle(title.isEmpty()?label:title)
                    .setMessage(label+"\n"+n.optString("pkg")+"\n通知频道："+n.optString("channel")+"\n\n"+detail)
                    .setPositiveButton("关闭",null).show());
            card.addView(buttons);
        }
        if(shown==0) list.addView(text(query.isEmpty()?"这里暂无通知":"没有匹配的通知",16));
        scroll.post(()->scroll.scrollTo(0,y));
    }
    private void change(JSONObject n,boolean restore) {
        if(busy) { Toast.makeText(this,"正在处理，请稍候",Toast.LENGTH_SHORT).show(); return; }
        busy=true; updateStatus();
        worker.execute(()->{
            String note;
            try {
                if(restore) {
                    // Remove the rule first, or the live listener would immediately hide the repost.
                    List<JSONObject> targets=new ArrayList<>();
                    if(n.optBoolean("summary")) for(JSONObject child:rows) {
                        if(!child.optBoolean("summary") && child.optString("pkg").equals(n.optString("pkg"))
                                && child.optString("group").equals(n.optString("group"))) targets.add(child);
                    }
                    targets.add(n);
                    for(JSONObject target:targets) NotificationStore.forget(this,target);
                    boolean restored=false,stillHidden=false;
                    for(JSONObject target:targets) {
                        JSONObject r=NotificationShell.run(this,"restore",target.getString("key"));
                        restored|=r.optBoolean("restored"); stillHidden|=r.optBoolean("snoozed");
                        if(r.optBoolean("restored")) NotificationStore.release(this,target,false);
                    }
                    if(stillHidden) throw new IllegalStateException("原通知仍在隐藏，请重试");
                    if(restored) note="已恢复原通知";
                    else note="已取消隐藏；原通知已结束，后续正常显示";
                } else {
                    List<JSONObject> targets=new ArrayList<>();
                    if(n.optBoolean("summary")) {
                        JSONArray active=snapshot.optJSONArray("active");
                        if(active!=null) for(int i=0;i<active.length();i++) {
                            JSONObject child=active.getJSONObject(i);
                            if(!child.optBoolean("summary") && child.optString("pkg").equals(n.optString("pkg"))
                                    && child.optString("group").equals(n.optString("group"))) targets.add(child);
                        }
                    }
                    if(targets.isEmpty()) targets.add(n);
                    for(JSONObject target:targets) NotificationStore.hide(this,target);
                    boolean ok=true;
                    for(JSONObject target:targets) {
                        JSONObject r=NotificationShell.run(this,"hide",target.getString("key"));
                        if(!r.optBoolean("snoozed")) ok=false;
                    }
                    note=ok?"已隐藏，下次出现会自动隐藏":"隐藏规则已保存；部分原通知已结束或系统拒绝隐藏";
                }
            } catch(Exception e) {
                note=restore?"规则已取消；系统通道暂不可用，原通知尚未恢复。可再次点击取消隐藏重试。"
                        :"隐藏规则已保存；系统通道暂不可用，请保持无线调试开启后刷新";
            }
            String message=note;
            handler.post(()->{ if(!isDestroyed()) { busy=false; Toast.makeText(this,message,Toast.LENGTH_LONG).show(); refresh(); } });
        });
    }
    @Override protected void onResume() { super.onResume(); visible=true; handler.post(periodic); }
    @Override protected void onPause() { visible=false; handler.removeCallbacks(periodic); super.onPause(); }
    @Override protected void onDestroy() { handler.removeCallbacksAndMessages(null); worker.shutdownNow(); super.onDestroy(); }
}
