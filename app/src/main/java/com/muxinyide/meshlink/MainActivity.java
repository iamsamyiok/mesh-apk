package com.muxinyide.meshlink;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class MainActivity extends Activity {
    private MqttClient client;
    private String deviceId;
    private String role = "visitor";
    private TextView statusText;
    private TextView chatStatus;
    private TextView chatText;
    private EditText inputText;
    private ArrayAdapter<String> visitorAdapter;
    private final List<String> visitorList = new ArrayList<>();
    private final List<String> chatLog = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String selectedVisitor = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);

        statusText = findViewById(R.id.status);
        chatStatus = findViewById(R.id.chatStatus);
        chatText = findViewById(R.id.chat);
        inputText = findViewById(R.id.input);
        visitorAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, visitorList);
        ListView visitorListView = findViewById(R.id.visitorList);
        visitorListView.setAdapter(visitorAdapter);
        visitorListView.setOnItemClickListener((parent, view, pos, id) -> {
            selectedVisitor = visitorList.get(pos);
            appendLog("→ 已选中: " + selectedVisitor);
        });

        deviceId = android.os.Build.MODEL + "_" + UUID.randomUUID().toString().substring(0, 8);

        Button btnAdmin = findViewById(R.id.btnAdmin);
        Button btnVisitor = findViewById(R.id.btnVisitor);
        Button btnSend = findViewById(R.id.btnSend);

        btnAdmin.setOnClickListener(v -> {
            role = "admin";
            connect();
            showChat();
        });
        btnVisitor.setOnClickListener(v -> {
            role = "visitor";
            connect();
            showChat();
        });
        btnSend.setOnClickListener(v -> {
            String text = inputText.getText().toString().trim();
            if (!text.isEmpty()) sendMessage(text);
        });
    }

    private void showChat() {
        findViewById(R.id.roleSelect).setVisibility(View.GONE);
        findViewById(R.id.chatArea).setVisibility(View.VISIBLE);
    }

    private void connect() {
        try {
            client = new MqttClient("tcp://broker.emqx.io:1883", "ml_" + deviceId, new MemoryPersistence());
            MqttConnectOptions opts = new MqttConnectOptions();
            opts.setAutomaticReconnect(true);
            opts.setConnectionTimeout(10);
            client.connect(opts);
            // 发布上线
            publish("freenotes/status/" + deviceId, "{\"device_id\":\"" + deviceId + "\",\"role\":\"" + role + "\",\"online\":true}");
            // 订阅
            if (role.equals("admin")) {
                client.subscribe("freenotes/status/+", 1, (topic, msg) -> {
                    String payload = new String(msg.getPayload(), StandardCharsets.UTF_8);
                    String devId = extractField(payload, "device_id");
                    String devRole = extractField(payload, "role");
                    if (!devId.equals(deviceId) && "visitor".equals(devRole)) {
                        handler.post(() -> {
                            if (!visitorList.contains(devId)) {
                                visitorList.add(devId);
                                visitorAdapter.notifyDataSetChanged();
                                appendLog("[上线] " + devId);
                            }
                        });
                    }
                });
                client.subscribe("freenotes/msg/+/+", 1, (topic, msg) -> {
                    String payload = new String(msg.getPayload(), StandardCharsets.UTF_8);
                    String from = extractField(payload, "from");
                    String content = extractField(payload, "content");
                    handler.post(() -> appendLog("[" + from + "] " + content));
                });
            } else {
                client.subscribe("freenotes/msg/+/" + deviceId, 1, (topic, msg) -> {
                    String payload = new String(msg.getPayload(), StandardCharsets.UTF_8);
                    String from = extractField(payload, "from");
                    String content = extractField(payload, "content");
                    handler.post(() -> appendLog("[" + from + "] " + content));
                });
            }
            handler.post(() -> {
                statusText.setText("已连接 · " + role + " · " + deviceId);
                chatStatus.setText("已连接 · " + role + " · " + deviceId);
            });
        } catch (Exception e) {
            handler.post(() -> {
                statusText.setText("连接失败: " + e.getMessage());
                chatStatus.setText("连接失败: " + e.getMessage());
            });
        }
    }

    private void sendMessage(String text) {
        try {
            String target = role.equals("admin") ? (selectedVisitor != null ? selectedVisitor : "all") : "admin";
            String topic = "freenotes/msg/" + deviceId + "/" + target;
            String payload = "{\"from\":\"" + deviceId + "\",\"type\":\"text\",\"content\":\"" + text + "\"}";
            client.publish(topic, payload.getBytes(StandardCharsets.UTF_8), 1, false);
            appendLog("[我→" + target + "] " + text);
            inputText.setText("");
        } catch (Exception e) {
            appendLog("[发送失败] " + e.getMessage());
        }
    }

    private void publish(String topic, String payload) {
        try {
            if (client != null && client.isConnected()) {
                client.publish(topic, payload.getBytes(StandardCharsets.UTF_8), 1, false);
            }
        } catch (Exception e) { /* ignore */ }
    }

    private void appendLog(String msg) {
        chatLog.add(msg);
        if (chatLog.size() > 200) chatLog.remove(0);
        chatText.setText(String.join("\n", chatLog));
    }

    private String extractField(String json, String field) {
        int idx = json.indexOf("\"" + field + "\":\"");
        if (idx < 0) return "";
        int start = idx + field.length() + 4;
        int end = json.indexOf("\"", start);
        return end > start ? json.substring(start, end) : "";
    }
}
