package com.gc.videoai;

import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import java.io.File;

public class MainActivity extends AppCompatActivity {
    private EditText scriptInput;
    private RadioButton rbShorts, rbHindi;
    private Button btnGenerate, btnOpen;
    private TextView statusText;
    private ProgressBar progressBar;
    private File lastVideoFile;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#12161c"));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 40, 32, 40);

        TextView title = new TextView(this);
        title.setText("🎬 GC Video AI (100% Free)");
        title.setTextColor(Color.parseColor("#00cec9"));
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 0, 0, 24);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("Har line (ya full stop '.') ek naya scene banayegi:");
        hint.setTextColor(Color.LTGRAY);
        hint.setTextSize(13);
        root.addView(hint);

        scriptInput = new EditText(this);
        scriptInput.setHint("Yahan apni story ya script likhein...\nExample:\nEk jungle mein ek sher rehta tha.\nWoh roz nadi par pani peene jata tha.");
        scriptInput.setTextColor(Color.WHITE);
        scriptInput.setHintTextColor(Color.GRAY);
        scriptInput.setBackgroundColor(Color.parseColor("#1e272e"));
        scriptInput.setPadding(24, 24, 24, 24);
        scriptInput.setMinLines(6);
        scriptInput.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 12, 0, 24);
        scriptInput.setLayoutParams(lp);
        root.addView(scriptInput);

        // Video Size Selection
        RadioGroup sizeGroup = new RadioGroup(this);
        sizeGroup.setOrientation(LinearLayout.HORIZONTAL);
        rbShorts = new RadioButton(this);
        rbShorts.setText("Shorts/Reels (9:16)   ");
        rbShorts.setTextColor(Color.WHITE);
        rbShorts.setChecked(true);
        RadioButton rbYoutube = new RadioButton(this);
        rbYoutube.setText("YouTube (16:9)");
        rbYoutube.setTextColor(Color.WHITE);
        sizeGroup.addView(rbShorts);
        sizeGroup.addView(rbYoutube);
        root.addView(sizeGroup);

        // Voice Language Selection
        RadioGroup langGroup = new RadioGroup(this);
        langGroup.setOrientation(LinearLayout.HORIZONTAL);
        rbHindi = new RadioButton(this);
        rbHindi.setText("Hindi AI Voice   ");
        rbHindi.setTextColor(Color.WHITE);
        rbHindi.setChecked(true);
        RadioButton rbEng = new RadioButton(this);
        rbEng.setText("English AI Voice");
        rbEng.setTextColor(Color.WHITE);
        langGroup.addView(rbHindi);
        langGroup.addView(rbEng);
        root.addView(langGroup);

        btnGenerate = new Button(this);
        btnGenerate.setText("🚀 Generate Unlimited AI Video");
        btnGenerate.setBackgroundColor(Color.parseColor("#00b894"));
        btnGenerate.setTextColor(Color.WHITE);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnLp.setMargins(0, 30, 0, 20);
        btnGenerate.setLayoutParams(btnLp);
        root.addView(btnGenerate);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        root.addView(progressBar);

        statusText = new TextView(this);
        statusText.setText("Ready! Script likh kar Generate dabayein.");
        statusText.setTextColor(Color.parseColor("#ffeaa7"));
        statusText.setPadding(0, 16, 0, 20);
        statusText.setGravity(Gravity.CENTER);
        root.addView(statusText);

        btnOpen = new Button(this);
        btnOpen.setText("▶️ Play / Share Video");
        btnOpen.setBackgroundColor(Color.parseColor("#0984e3"));
        btnOpen.setTextColor(Color.WHITE);
        btnOpen.setEnabled(false);
        root.addView(btnOpen);

        scroll.addView(root);
        setContentView(scroll);

        btnGenerate.setOnClickListener(v -> {
            String script = scriptInput.getText().toString().trim();
            if (script.isEmpty()) {
                Toast.makeText(this, "Pehle script likhein!", Toast.LENGTH_SHORT).show();
                return;
            }
            btnGenerate.setEnabled(false);
            btnOpen.setEnabled(false);
            boolean isShorts = rbShorts.isChecked();
            boolean isHindi = rbHindi.isChecked();

            new Thread(() -> {
                VideoEngine.createVideo(this, script, isShorts, isHindi, new VideoEngine.Callback() {
                    @Override
                    public void onProgress(int pct, String msg) {
                        runOnUiThread(() -> {
                            progressBar.setProgress(pct);
                            statusText.setText(msg);
                        });
                    }

                    @Override
                    public void onComplete(File videoFile) {
                        runOnUiThread(() -> {
                            lastVideoFile = videoFile;
                            btnGenerate.setEnabled(true);
                            btnOpen.setEnabled(true);
                            statusText.setText("✅ Video Saved in Movies/GCVideoAI!\n" + videoFile.getName());
                        });
                    }

                    @Override
                    public void onError(String err) {
                        runOnUiThread(() -> {
                            btnGenerate.setEnabled(true);
                            statusText.setText("❌ Error: " + err);
                        });
                    }
                });
            }).start();
        });

        btnOpen.setOnClickListener(v -> {
            if (lastVideoFile != null && lastVideoFile.exists()) {
                Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".provider", lastVideoFile);
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(uri, "video/mp4");
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(intent, "Play Video"));
            }
        });
    }
}
