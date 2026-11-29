package com.cse322.homecontrol;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final String PREFS = "homecontrol";
    private static final String KEY_LOG = "doorlog";
    private static final int REQ_BT = 1;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final List<String> doorLog = new ArrayList<>();

    private BluetoothAdapter adapter;
    private BluetoothSocket socket;
    private OutputStream out;
    private volatile boolean connected = false;
    private boolean updatingFromBoard = false;
    private String lastDoor = null;

    private TextView statusView;
    private TextView tempView;
    private TextView doorView;
    private TextView alertView;
    private SwitchCompat lampSwitch;
    private SwitchCompat plugSwitch;
    private EditText limitInput;
    private ArrayAdapter<String> logAdapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        BluetoothManager manager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = manager == null ? null : manager.getAdapter();
        loadLog();
        buildUi();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));

        statusView = new TextView(this);
        statusView.setText("Not connected");
        statusView.setTextSize(16);
        root.addView(statusView);

        Button connectBtn = new Button(this);
        connectBtn.setText("Connect to HC-05");
        connectBtn.setOnClickListener(v -> onConnectClicked());
        root.addView(connectBtn);

        alertView = new TextView(this);
        alertView.setText("ALERT: temperature above the limit!");
        alertView.setTextColor(Color.WHITE);
        alertView.setBackgroundColor(Color.RED);
        alertView.setGravity(Gravity.CENTER);
        alertView.setPadding(dp(8), dp(8), dp(8), dp(8));
        alertView.setVisibility(View.GONE);
        root.addView(alertView);

        lampSwitch = new SwitchCompat(this);
        lampSwitch.setText("Lamp");
        lampSwitch.setTextSize(18);
        lampSwitch.setPadding(0, dp(8), 0, dp(8));
        lampSwitch.setOnCheckedChangeListener((b, checked) -> onSwitchChanged(b, "LAMP:", checked));
        root.addView(lampSwitch);

        plugSwitch = new SwitchCompat(this);
        plugSwitch.setText("Plug");
        plugSwitch.setTextSize(18);
        plugSwitch.setPadding(0, dp(8), 0, dp(8));
        plugSwitch.setOnCheckedChangeListener((b, checked) -> onSwitchChanged(b, "PLUG:", checked));
        root.addView(plugSwitch);

        doorView = new TextView(this);
        doorView.setText("Door: --");
        doorView.setTextSize(18);
        root.addView(doorView);

        tempView = new TextView(this);
        tempView.setText("Temperature: -- C");
        tempView.setTextSize(18);
        root.addView(tempView);

        LinearLayout limitRow = new LinearLayout(this);
        limitRow.setOrientation(LinearLayout.HORIZONTAL);
        limitInput = new EditText(this);
        limitInput.setHint("Limit (C)");
        limitInput.setText("30");
        limitInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        limitRow.addView(limitInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button limitBtn = new Button(this);
        limitBtn.setText("Set limit");
        limitBtn.setOnClickListener(v -> onSetLimit());
        limitRow.addView(limitBtn);
        root.addView(limitRow);

        TextView logTitle = new TextView(this);
        logTitle.setText("Door log");
        logTitle.setTextSize(18);
        logTitle.setPadding(0, dp(12), 0, dp(4));
        root.addView(logTitle);

        Button clearBtn = new Button(this);
        clearBtn.setText("Clear log");
        clearBtn.setOnClickListener(v -> {
            doorLog.clear();
            saveLog();
            logAdapter.notifyDataSetChanged();
        });
        root.addView(clearBtn);

        logAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, doorLog);
        ListView listView = new ListView(this);
        listView.setAdapter(logAdapter);
        root.addView(listView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    // ---------- connection ----------

    private void onConnectClicked() {
        if (adapter == null) {
            toast("This phone has no Bluetooth");
            return;
        }
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT);
            return;
        }
        showDevices();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BT && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            showDevices();
        } else if (requestCode == REQ_BT) {
            toast("Bluetooth permission is required");
        }
    }

    @SuppressLint("MissingPermission")
    private void showDevices() {
        if (!adapter.isEnabled()) {
            toast("Turn Bluetooth on first");
            return;
        }
        Set<BluetoothDevice> bonded = adapter.getBondedDevices();
        if (bonded == null || bonded.isEmpty()) {
            toast("Pair the HC-05 in the phone's Bluetooth settings first");
            return;
        }
        final List<BluetoothDevice> devices = new ArrayList<>(bonded);
        String[] names = new String[devices.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = devices.get(i).getName() + "\n" + devices.get(i).getAddress();
        }
        new AlertDialog.Builder(this)
                .setTitle("Choose the HC-05")
                .setItems(names, (d, which) -> connect(devices.get(which)))
                .show();
    }

    @SuppressLint("MissingPermission")
    private void connect(final BluetoothDevice device) {
        closeConnection();
        statusView.setText("Connecting...");
        final String name = device.getName();
        new Thread(() -> {
            try {
                adapter.cancelDiscovery();
                BluetoothSocket s = device.createRfcommSocketToServiceRecord(SPP_UUID);
                s.connect();
                socket = s;
                out = s.getOutputStream();
                connected = true;
                lastDoor = null;
                ui.post(() -> statusView.setText("Connected to " + name));
                send("STATUS?");
                readLoop(s);
            } catch (IOException e) {
                connected = false;
                ui.post(() -> statusView.setText("Connection failed"));
                closeConnection();
            }
        }).start();
    }

    private void readLoop(BluetoothSocket s) {
        try {
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            String line;
            while (connected && (line = reader.readLine()) != null) {
                final String msg = line.trim();
                if (!msg.isEmpty()) {
                    ui.post(() -> handleMessage(msg));
                }
            }
        } catch (IOException e) {
            // connection closed
        }
        connected = false;
        ui.post(() -> statusView.setText("Disconnected"));
        closeConnection();
    }

    private void closeConnection() {
        connected = false;
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
        socket = null;
        out = null;
    }

    private void send(final String command) {
        writer.execute(() -> {
            try {
                if (out != null) {
                    out.write((command + "\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }
            } catch (IOException e) {
                connected = false;
            }
        });
    }

    // ---------- UI actions ----------

    private void onSwitchChanged(CompoundButton button, String prefix, boolean checked) {
        if (updatingFromBoard) return;
        if (!connected) {
            toast("Not connected");
            setSwitch((SwitchCompat) button, !checked);
            return;
        }
        send(prefix + (checked ? "1" : "0"));
    }

    private void onSetLimit() {
        String text = limitInput.getText().toString().trim();
        if (text.isEmpty()) {
            toast("Enter a whole number");
            return;
        }
        if (!connected) {
            toast("Not connected");
            return;
        }
        send("LIMIT:" + text);
    }

    private void setSwitch(SwitchCompat s, boolean value) {
        updatingFromBoard = true;
        s.setChecked(value);
        updatingFromBoard = false;
    }

    // ---------- messages from the board ----------

    private void handleMessage(String line) {
        if (line.startsWith("TEMP:")) {
            try {
                double t = Double.parseDouble(line.substring(5).trim());
                tempView.setText(String.format(Locale.US, "Temperature: %.1f C", t));
            } catch (NumberFormatException ignored) {
            }
        } else if (line.startsWith("DOOR:")) {
            String state = line.substring(5).trim().toUpperCase(Locale.US);
            doorView.setText("Door: " + state);
            if (lastDoor != null && !lastDoor.equals(state)) {
                addLog(state.equals("OPEN") ? "Door OPENED" : "Door CLOSED");
            }
            lastDoor = state;
        } else if (line.startsWith("ALARM:")) {
            boolean on = line.endsWith("1");
            alertView.setVisibility(on ? View.VISIBLE : View.GONE);
        } else if (line.startsWith("ACK:LAMP:")) {
            setSwitch(lampSwitch, line.endsWith("1"));
        } else if (line.startsWith("ACK:PLUG:")) {
            setSwitch(plugSwitch, line.endsWith("1"));
        } else if (line.startsWith("ACK:LIMIT:")) {
            toast("Limit set to " + line.substring(10).trim());
        }
    }

    // ---------- door log ----------

    private void addLog(String event) {
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date());
        doorLog.add(0, stamp + "   " + event);
        saveLog();
        logAdapter.notifyDataSetChanged();
    }

    private void saveLog() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        StringBuilder sb = new StringBuilder();
        for (String s : doorLog) sb.append(s).append('\n');
        p.edit().putString(KEY_LOG, sb.toString()).apply();
    }

    private void loadLog() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String saved = p.getString(KEY_LOG, "");
        for (String s : saved.split("\n")) {
            if (!s.isEmpty()) doorLog.add(s);
        }
    }

    private void toast(String m) {
        Toast.makeText(this, m, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        closeConnection();
        writer.shutdownNow();
    }
}
