package com.muxinyide.meshlink;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class MainActivity extends Activity {
    private MqttClient client;
    private String deviceId;
    private String role = "visitor";
    private TextView statusText;
    private TextView chatStatus;
    private TextView chatTitle;
    private TextView targetText;
    private EditText inputText;

    private ArrayAdapter<String> visitorAdapter;
    private final List<String> visitorList = new ArrayList<>();
    private String selectedVisitor = null;

    private MsgAdapter msgAdapter;
    private final List<Msg> msgs = new ArrayList<>();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable heartbeat;

    private static class Msg {
        final String from;
        final String text;
        final boolean mine;
        Msg(String from, String text, boolean mine) { this.from = from; this.text = text; this.mine = mine; }
    }

    private class MsgAdapter extends BaseAdapter {
        @Override public int getCount() { return msgs.size(); }
        @Override public Object getItem(int position) { return msgs.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convertView, ViewGroup parent) {
            Msg m = msgs.get(position);
            LayoutInflater inf = getLayoutInflater();
            View row = inf.inflate(m.mine ? R.layout.row_msg_me : R.layout.row_msg_other, parent, false);
            TextView bubble = row.findViewById(m.mine ? R.id.bubbleMe : R.id.bubbleOther);
            if (!m.mine) {
                TextView name = row.findViewById(R.id.senderName);
                name.setText(m.from.isEmpty() ? "系统" : m.from);
            }
            bubble.setText(m.text);
            bubble.setOnLongClickListener(v -> { copyText(m.text); return true; });
            return row;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);

        statusText = findViewById(R.id.status);
        chatStatus = findViewById(R.id.chatStatus);
        chatTitle = findViewById(R.id.chatTitle);
        targetText = findViewById(R.id.targetText);
        inputText = findViewById(R.id.input);

        msgAdapter = new MsgAdapter();
        ListView chatList = findViewById(R.id.chatList);
        chatList.setAdapter(msgAdapter);
        chatList.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);
        chatList.setStackFromBottom(false); // 修复: 消息从顶部开始显示, 不再下半截悬空

        visitorAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, visitorList) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                TextView tv = v.findViewById(android.R.id.text1);
                String item = visitorList.get(position);
                boolean sel = item.equals(selectedVisitor);
                tv.setText(sel ? "● " + item + "（发送目标）" : item);
                tv.setTextColor(sel ? 0xFF5B7CFA : 0xFF3C3C43);
                tv.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                v.setBackgroundColor(sel ? 0x145B7CFA : 0x00000000);
                return v;
            }
        };
        ListView visitorListView = findViewById(R.id.visitorList);
        visitorListView.setAdapter(visitorAdapter);
        visitorListView.setOnItemClickListener((parent, view, pos, id) -> {
            String name = visitorList.get(pos);
            if (name.equals(selectedVisitor)) {
                selectedVisitor = null;
                appendLog(new Msg("", "已取消指定发送目标", false));
            } else {
                selectedVisitor = name;
            }
            updateTarget();
            visitorAdapter.notifyDataSetChanged();
        });
        // 点"发送目标"文字也可取消指定
        targetText.setOnClickListener(v -> {
            if (selectedVisitor != null) {
                selectedVisitor = null;
                updateTarget();
                visitorAdapter.notifyDataSetChanged();
            }
        });

        deviceId = android.os.Build.MODEL + "_" + UUID.randomUUID().toString().substring(0, 8);

        Button btnAdmin = findViewById(R.id.btnAdmin);
        Button btnVisitor = findViewById(R.id.btnVisitor);
        Button btnSend = findViewById(R.id.btnSend);

        btnAdmin.setOnClickListener(v -> { role = "admin"; connect(); showChat(); });
        btnVisitor.setOnClickListener(v -> { role = "visitor"; connect(); showChat(); });
        btnSend.setOnClickListener(v -> {
            String text = inputText.getText().toString().trim();
            if (!text.isEmpty()) sendMessage(text);
        });

        TextView btnBack = findViewById(R.id.btnBack);
        TextView btnExit = findViewById(R.id.btnExit);
        btnBack.setOnClickListener(v -> backToRoleSelect());
        btnExit.setOnClickListener(v -> exitApp());
    }

    private void shutdownMqtt() {
        if (heartbeat != null) handler.removeCallbacks(heartbeat);
        try {
            if (client != null) client.disconnectForcibly(300);
        } catch (Exception e) { /* ignore */ }
        client = null;
    }

    private void backToRoleSelect() {
        shutdownMqtt();
        role = "visitor";
        selectedVisitor = null;
        visitorList.clear();
        visitorAdapter.notifyDataSetChanged();
        msgs.clear();
        msgAdapter.notifyDataSetChanged();
        statusText.setText("未连接");
        chatStatus.setText("");
        chatStatus.setTextColor(0xFF8E8E93);
        findViewById(R.id.chatArea).setVisibility(View.GONE);
        findViewById(R.id.roleSelect).setVisibility(View.VISIBLE);
        Toast.makeText(this, "已断开连接", Toast.LENGTH_SHORT).show();
    }

    private void exitApp() {
        shutdownMqtt();
        finishAffinity();
        System.exit(0);
    }

    private void showChat() {
        findViewById(R.id.roleSelect).setVisibility(View.GONE);
        findViewById(R.id.chatArea).setVisibility(View.VISIBLE);
        boolean isAdmin = role.equals("admin");
        findViewById(R.id.visitorPanel).setVisibility(isAdmin ? View.VISIBLE : View.GONE);
        chatTitle.setText("MeshLink · " + (isAdmin ? "管理员" : "访客"));
        updateTarget();
    }

    private void updateTarget() {
        if (targetText == null || !role.equals("admin")) return;
        targetText.setText(selectedVisitor != null
                ? "发送目标: " + selectedVisitor + "（点此取消）"
                : "发送目标: 全体");
        TextView hint = findViewById(R.id.visitorHint);
        hint.setText(visitorList.isEmpty() ? "在线设备为空，等待访客上线…"
                : "在线设备 " + visitorList.size() + " 台（点按选中为发送目标）");
    }

    private void connect() {
        try {
            if (heartbeat != null) handler.removeCallbacks(heartbeat);
            client = new MqttClient("tcp://broker.emqx.io:1883", "ml_" + deviceId, new MemoryPersistence());
            MqttConnectOptions opts = new MqttConnectOptions();
            opts.setAutomaticReconnect(true);
            opts.setConnectionTimeout(10);
            client.connect(opts);
            publish("freenotes/status/" + deviceId,
                    "{\"device_id\":\"" + jsonEscape(deviceId) + "\",\"role\":\"" + role + "\",\"online\":true}");

            if (role.equals("admin")) {
                client.subscribe("freenotes/status/+", 1, (topic, msg) -> {
                    String payload = new String(msg.getPayload(), StandardCharsets.UTF_8);
                    String devId = extractField(payload, "device_id");
                    String devRole = extractField(payload, "role");
                    boolean online = extractBool(payload, "online");
                    if (devId.isEmpty() || devId.equals(deviceId) || !"visitor".equals(devRole)) return;
                    handler.post(() -> {
                        boolean changed;
                        if (online) {
                            changed = !visitorList.contains(devId);
                            if (changed) appendLog(new Msg("", devId + " 上线了", false));
                        } else {
                            changed = visitorList.remove(devId);
                            if (changed) appendLog(new Msg("", devId + " 下线了", false));
                            if (devId.equals(selectedVisitor)) { selectedVisitor = null; updateTarget(); }
                        }
                        if (changed) visitorAdapter.notifyDataSetChanged();
                    });
                });
                client.subscribe("freenotes/msg/+/+", 1, (topic, msg) -> {
                    String payload = new String(msg.getPayload(), StandardCharsets.UTF_8);
                    String from = extractField(payload, "from");
                    if (from.isEmpty() || from.equals(deviceId)) return; // 过滤自我回声
                    String content = extractField(payload, "content");
                    handler.post(() -> appendLog(new Msg(from, content, false)));
                });
            } else {
                // 点对点: 发给我的
                client.subscribe("freenotes/msg/+/" + deviceId, 1, (topic, msg) -> {
                    String payload = new String(msg.getPayload(), StandardCharsets.UTF_8);
                    String from = extractField(payload, "from");
                    String content = extractField(payload, "content");
                    handler.post(() -> appendLog(new Msg(from, content, false)));
                });
                // 广播: 管理员发"全体"
                client.subscribe("freenotes/msg/+/all", 1, (topic, msg) -> {
                    String payload = new String(msg.getPayload(), StandardCharsets.UTF_8);
                    String from = extractField(payload, "from");
                    if (from.equals(deviceId)) return;
                    String content = extractField(payload, "content");
                    handler.post(() -> appendLog(new Msg(from, content, false)));
                });
            }
            handler.post(() -> {
                String s = "● 已连接 · " + (role.equals("admin") ? "管理员" : "访客") + " · " + deviceId;
                statusText.setText(s);
                chatStatus.setText(s);
                chatStatus.setTextColor(0xFF34A853);
            });
            // 心跳: 每 30 秒重发上线状态, 迟到加入的管理员也能发现设备
            heartbeat = new Runnable() {
                @Override public void run() {
                    publish("freenotes/status/" + deviceId,
                            "{\"device_id\":\"" + jsonEscape(deviceId) + "\",\"role\":\"" + role + "\",\"online\":true}");
                    handler.postDelayed(this, 30000);
                }
            };
            handler.postDelayed(heartbeat, 30000);
        } catch (Exception e) {
            handler.post(() -> {
                String s = "连接失败: " + e.getMessage();
                statusText.setText(s);
                chatStatus.setText(s);
            });
        }
    }

    private void sendMessage(String text) {
        try {
            if (client == null) { Toast.makeText(this, "尚未连接", Toast.LENGTH_SHORT).show(); return; }
            String target = role.equals("admin") ? (selectedVisitor != null ? selectedVisitor : "all") : "admin";
            String topic = "freenotes/msg/" + deviceId + "/" + target;
            String payload = "{\"from\":\"" + jsonEscape(deviceId) + "\",\"type\":\"text\",\"content\":\"" + jsonEscape(text) + "\"}";
            client.publish(topic, payload.getBytes(StandardCharsets.UTF_8), 1, false);
            appendLog(new Msg(deviceId, text, true));
            inputText.setText("");
        } catch (Exception e) {
            Toast.makeText(this, "发送失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void copyText(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("msg", text));
        Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
    }

    private void appendLog(Msg m) {
        msgs.add(m);
        if (msgs.size() > 200) msgs.remove(0);
        msgAdapter.notifyDataSetChanged();
    }

    private void publish(String topic, String payload) {
        try {
            if (client != null && client.isConnected()) {
                client.publish(topic, payload.getBytes(StandardCharsets.UTF_8), 1, false);
            }
        } catch (Exception e) { /* ignore */ }
    }

    private String jsonEscape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    private String extractField(String json, String field) {
        int idx = json.indexOf("\"" + field + "\":\"");
        if (idx < 0) return "";
        int start = idx + field.length() + 4;
        int end = json.indexOf("\"", start);
        return end > start ? json.substring(start, end) : "";
    }

    private boolean extractBool(String json, String field) {
        int idx = json.indexOf("\"" + field + "\":");
        if (idx < 0) return false;
        String rest = json.substring(idx + field.length() + 2).trim();
        return rest.startsWith("true");
    }
}
