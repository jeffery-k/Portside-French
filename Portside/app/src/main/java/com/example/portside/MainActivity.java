package com.example.portside;

import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.room.Room;

import com.example.portside.dictionary.DictionaryDao;
import com.example.portside.dictionary.DictionaryDatabase;
import com.example.portside.dictionary.Foreign;
import com.example.portside.dictionary.Gender;
import com.example.portside.dictionary.Meaning;
import com.example.portside.dictionary.Native;
import com.example.portside.util.AttemptsHelper;
import com.example.portside.util.ExceptionHandler;
import com.example.portside.util.WordPool;
import com.example.portside.util.WordWrapper;
import com.google.android.material.chip.Chip;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

public class MainActivity extends AppCompatActivity {
    private static final int START_POOL_SIZE = 8;
    private static final double REORDER_POWER_SCALE = 0.7;
    private static final double CONFIDENCE_DAILY_DECAY = 1;
    private static final double DEFAULT_CONFIDENCE_LIMIT = .5;
    private static final int DEPTH_TO_BREADTH_RATIO = 9;
    private static final double CONFIDENCE_RANDOMNESS = 1;
    private static final double MIN_TO_BIN_THRESHOLD = 0.05;
    private static final int INCORRECT_SHIFT_MINIMUM = 5;
    private static final int INCORRECT_SHIFT_MAXIMUM = 10;
    private static final int NATIVE_COLOR = Color.rgb(150, 150, 40);
    private static final int FOREIGN_COLOR = Color.rgb(10, 40, 120);
    private static final int CORRECT_COLOR = Color.rgb(10, 120, 40);
    private static final int INCORRECT_COLOR = Color.rgb(120, 10, 40);
    private static final float SHAKE_THRESHOLD = 48f;
    private static final float SHAKE_DECAY = 0.5f;
    private static final int SHUFFLE_COOLDOWN = 3000;  // 3 seconds in milliseconds

    private static final long[] VIBRATE_TIMINGS = new long[]{
            20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20,
            20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20,
    };
    private static final int[] VIBRATE_AMPLITUDES = new int[]{
            40, 60, 80, 160, 140, 40, 30, 0, 0, 0, 0, 0,
            30, 60, 80, 100, 100, 80, 60, 50, 40, 30, 0, 0,
    };

    private DictionaryDao dao;

    private View nextView;
    private TextView correctView;
    private TextView wordView;
    private TextView streakView;
    private TextView poolView;
    private TextView confidenceView;
    private ScrollView translationsView;
    private LinearLayout translationsLayout;
    private RadioGroup genderGroup;
    private RadioButton neuterButton;
    private EditText submissionText;
    private Chip lockChip;
    private Chip editChip;

    private SensorManager sensorManager;
    private Sensor accelerometer;
    private SensorEventListener sensorListener;
    private float acceleration;
    private float currentAcceleration;
    private float lastAcceleration;
    private long lastShakeTime;

    private Map<String, Foreign> foreignMap;
    private Map<String, Native> nativeMap;
    private Map<String, List<Meaning>> foreignMeanings;
    private Map<String, List<Meaning>> nativeMeanings;
    private Map<String, Integer> foreignFrequencies;
    private Map<String, Integer> nativeFrequencies;
    private List<Meaning> meaningsReserve;
    private WordPool pool;
    private List<Meaning> matches;
    private boolean needsFlush;
    private WordPool debt;
    private VibrationEffect vibe;

    private int wordIndex = 0;
    private int streak = 0;
    private int wordsSinceReorder = 0;
    private long reorderCount = 0;
    private String history = "0000000000";
    private String wrongAnswer = null;

    private void init() {
        this.sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            this.accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        }

        this.acceleration = SensorManager.GRAVITY_EARTH;
        this.currentAcceleration = SensorManager.GRAVITY_EARTH;
        this.lastAcceleration = SensorManager.GRAVITY_EARTH;
        this.lastShakeTime = System.currentTimeMillis();

        this.sensorListener = new SensorEventListener() {
            @Override
            public void onSensorChanged(SensorEvent event) {
                float x = event.values[0];
                float y = event.values[1];
                float z = event.values[2];

                MainActivity.this.lastAcceleration = currentAcceleration;
                MainActivity.this.currentAcceleration = (float) Math.sqrt((x * x + y * y + z * z));
                float delta = Math.abs(currentAcceleration - lastAcceleration);

                MainActivity.this.acceleration = acceleration * SHAKE_DECAY + delta;
                if (acceleration > SHAKE_THRESHOLD) {
                    long currentTime = System.currentTimeMillis();
                    if (currentTime - lastShakeTime > SHUFFLE_COOLDOWN) {
                        MainActivity.this.lastShakeTime = currentTime;
                        MainActivity.this.reorder();
                        MainActivity.this.setup();
                    }
                }
            }

            @Override
            public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        };

        DictionaryDatabase db = Room.databaseBuilder(
                getApplicationContext(), DictionaryDatabase.class, "dictionary.db"
        ).createFromAsset("dictionary.db").allowMainThreadQueries().build();
        this.dao = db.dictionaryDao();
        this.foreignMap = new HashMap<>();
        this.nativeMap = new HashMap<>();
        this.foreignMeanings = new HashMap<>();
        this.nativeMeanings = new HashMap<>();
        this.foreignFrequencies = new HashMap<>();
        this.nativeFrequencies = new HashMap<>();
        this.meaningsReserve = new ArrayList<>();
        this.pool = new WordPool();
        this.matches = new ArrayList<>();
        this.needsFlush = true;
        this.debt = new WordPool();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            this.vibe = VibrationEffect.createWaveform(VIBRATE_TIMINGS, VIBRATE_AMPLITUDES, -1);
        } else {
            this.vibe = null;
        }

        List<Foreign> allForeigns = dao.getAllForeigns();
        List<Native> allNatives = dao.getAllNatives();
        List<Meaning> allMeanings = dao.getAllMeanings();

        for (Foreign foreignWord : allForeigns) {
            this.foreignMap.put(foreignWord.word, foreignWord);
            if (foreignWord.modified != null) {
                WordWrapper foreignWrapper = new WordWrapper(dao, foreignWord);
                if (foreignWrapper.getSuccess() > MIN_TO_BIN_THRESHOLD) {
                    this.pool.add(foreignWrapper);
                } else {
                    this.debt.add(foreignWrapper);
                }
            }
        }

        for (Native nativeWord : allNatives) {
            this.nativeMap.put(nativeWord.word, nativeWord);
            if (nativeWord.modified != null) {
                WordWrapper nativeWrapper = new WordWrapper(dao, nativeWord);
                if (nativeWrapper.getSuccess() > MIN_TO_BIN_THRESHOLD) {
                    this.pool.add(nativeWrapper);
                } else {
                    this.debt.add(nativeWrapper);
                }
            }
        }

        for (Meaning meaning : allMeanings) {
            if (
                    !pool.containsForeign(meaning.foreignWord) &&
                            !pool.containsNative(meaning.nativeWord)
            ) {
                this.meaningsReserve.add(meaning);
            }

            if (!foreignMeanings.containsKey(meaning.foreignWord)) {
                foreignMeanings.put(meaning.foreignWord, new ArrayList<>());
            }
            foreignMeanings.get(meaning.foreignWord).add(meaning);
            foreignFrequencies.merge(meaning.foreignWord, meaning.frequency, Math::min);

            if (!nativeMeanings.containsKey(meaning.nativeWord)) {
                nativeMeanings.put(meaning.nativeWord, new ArrayList<>());
            }
            nativeMeanings.get(meaning.nativeWord).add(meaning);
            nativeFrequencies.merge(meaning.nativeWord, meaning.frequency, Math::min);
        }
        this.meaningsReserve.sort(Comparator.comparingInt(o -> o.frequency));

        while (pool.size() < START_POOL_SIZE) {
            if (!this.growPool()) {
                break;
            }
        }

        this.nextView = findViewById(R.id.next);
        this.correctView = findViewById(R.id.correct);
        this.wordView = findViewById(R.id.word);
        this.streakView = findViewById(R.id.streak);
        this.poolView = findViewById(R.id.pool);
        this.confidenceView = findViewById(R.id.confidence);
        this.translationsView = findViewById(R.id.translations);
        this.translationsLayout = findViewById(R.id.translations_text);
        this.genderGroup = findViewById(R.id.gender);
        this.neuterButton = findViewById(R.id.neuter);
        this.submissionText = findViewById(R.id.submission);
        this.lockChip = findViewById(R.id.lock);
        this.editChip = findViewById(R.id.edit);

        this.lockChip.setChecked(true);
        this.submissionText.setOnEditorActionListener(
                (v, actionId, event) -> {
                    if (
                            actionId == EditorInfo.IME_ACTION_DONE &&
                                    correctView.getVisibility() != View.VISIBLE
                    ) {
                        this.submit(v.getText().toString(), getSelectedGender());
                        return true;
                    }
                    return false;
                }
        );
        this.submissionText.setOnFocusChangeListener(
                (v, hasFocus) -> {
                    if (hasFocus) {
                        try {
                            Thread.sleep(300);
                        } catch (InterruptedException ignored) {
                        }
                        WindowInsetsControllerCompat controller =
                                WindowCompat.getInsetsController(getWindow(), submissionText);
                        controller.show(WindowInsetsCompat.Type.ime());
                    }
                }
        );

        this.nextView.setOnTouchListener(
                (v, event) -> {
                    if (
                            event.getAction() == MotionEvent.ACTION_UP &&
                                    correctView.getVisibility() == View.VISIBLE
                    ) {
                        v.performClick();
                        this.next(isCorrect());
                    }
                    return true;
                }
        );

        this.editChip.setOnCheckedChangeListener(
                (buttonView, isChecked) -> updateTranslationsLayout()
        );

        this.reorder();
        this.setup();
    }

    private boolean isCorrect() {
        return !matches.isEmpty();  // lazy
//        return getWordMeanings().size() == matches.size();
    }

    private void setup() {
        // Handling meaninglessness
        if (needsFlush) {
            Set<WordWrapper> flush = new HashSet<>();
            for (WordWrapper word : pool) {
                if (getWordMeanings(word).isEmpty()) {
                    flush.add(word);
                }
            }
            for (WordWrapper word : flush) {
                this.pool.remove(word);
            }
            this.needsFlush = false;
        }

        while (!lockChip.isChecked() && getConfidence() >= DEFAULT_CONFIDENCE_LIMIT) {
            if (!this.growPool()) {
                break;
            }
        }
        this.matches.clear();
        this.wrongAnswer = null;

        this.streakView.setText(String.format("Streak: %d", streak));
        this.poolView.setText(String.format("Pool: %d", pool.size()));
        this.confidenceView.setText(String.format(
                "Confidence: %d | %d | %.3f",
                (int) (getConfidence(this.pool.get(wordIndex), false) * 100),
                (int) (AttemptsHelper.getSuccess(history) * 100),
                getConfidence() * 100
        ));

        this.editChip.setChecked(false);
        this.editChip.setVisibility(View.INVISIBLE);
        this.lockChip.setVisibility(View.VISIBLE);
        this.correctView.setVisibility(View.INVISIBLE);
        this.translationsView.setVisibility(View.INVISIBLE);
        this.translationsLayout.removeAllViews();
        this.genderGroup.setVisibility(View.VISIBLE);
        this.neuterButton.setChecked(true);
        this.submissionText.setVisibility(View.VISIBLE);
        this.submissionText.setText("");

        WordWrapper word = this.pool.get(wordIndex);
        String languageIndicator = word.isForeign() ? "(fr.)" : "(en.)";
        this.wordView.setText(String.format("   %s   \n%s", word.getWord(), languageIndicator));
        if (!word.isForeign()) {
            this.wordView.setBackgroundColor(NATIVE_COLOR);
        } else {
            this.wordView.setBackgroundColor(FOREIGN_COLOR);
        }

        this.submissionText.requestFocus();
    }

    private void showBack() {
        this.lockChip.setVisibility(View.INVISIBLE);
        this.editChip.setVisibility(View.VISIBLE);
        this.correctView.setVisibility(View.VISIBLE);
        this.translationsView.setVisibility(View.VISIBLE);
        this.genderGroup.setVisibility(View.INVISIBLE);
        this.submissionText.setVisibility(View.INVISIBLE);

        if (isCorrect()) {
            this.correctView.setText("   Correct!   ");
            this.correctView.setBackgroundColor(CORRECT_COLOR);
        } else {
            this.correctView.setText("   Wrong   ");
            this.correctView.setBackgroundColor(INCORRECT_COLOR);
        }
        updateTranslationsLayout();

        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), submissionText);
        controller.hide(WindowInsetsCompat.Type.ime());
    }

    private void updateTranslationsLayout() {
        this.translationsLayout.removeAllViews();

        if (wrongAnswer != null) {
            TextView wrongText = new TextView(this);
            wrongText.setText(String.format("> %s", wrongAnswer));
            wrongText.setTextSize(18);
            wrongText.setPadding(4, 4, 4, 12);
            this.translationsLayout.addView(wrongText);
        }

        WordWrapper word = pool.get(wordIndex);
        List<Meaning> meanings = getWordMeanings(!editChip.isChecked());
        for (Meaning meaning : meanings) {
            TextView meaningText = new TextView(this);
            String translation = word.isForeign() ? meaning.nativeWord : meaning.foreignWord;
            Gender gender = meaning.getGender();
            translation += " | " + meaning.part +
                    (gender == Gender.NEUTER ? "" : " " + gender.name().toLowerCase());
            meaningText.setText(translation);
            meaningText.setTextSize(18);
            meaningText.setPadding(4, 4, 12, 12);
            if (matches.contains(meaning)) {
                meaningText.setBackgroundColor(CORRECT_COLOR);
            } else {
                meaningText.setBackgroundColor(INCORRECT_COLOR);
            }
            if (!editChip.isChecked()) {
                this.translationsLayout.addView(meaningText);
            } else {
                HorizontalScrollView horizontalScrollView = new HorizontalScrollView(this);
                LinearLayout rowLayout = new LinearLayout(this);
                rowLayout.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                rowLayout.setLayoutParams(rowParams);
                rowLayout.addView(meaningText);
                Chip enableChip = new Chip(this);
                enableChip.setText("Enabled");
                enableChip.setCheckable(true);
                enableChip.setChecked(meaning.enabled);
                enableChip.setOnCheckedChangeListener(
                        (buttonView, isChecked) -> {
                            meaning.enabled = isChecked;
                            dao.updateMeaning(meaning);
                            if (!isChecked) {
                                this.needsFlush = true;
                            }
                        }
                );
                TextView paddingText = new TextView(this);
                paddingText.setText("    ");
                rowLayout.addView(paddingText);
                rowLayout.addView(enableChip);
                horizontalScrollView.addView(rowLayout);
                this.translationsLayout.addView(horizontalScrollView);
            }
        }
    }

    private void next(boolean correct) {
        if (correct) {
            this.streak++;
        } else {
            this.streak = 0;
        }
        this.history = AttemptsHelper.createUpdatedAttempts(history, correct);

        this.pool.get(wordIndex).attempt(correct);
        if (!correct) {
            int moveIndex = (
                    wordIndex +
                            (new Random()).nextInt(
                                    INCORRECT_SHIFT_MAXIMUM - INCORRECT_SHIFT_MINIMUM
                            ) +
                            INCORRECT_SHIFT_MINIMUM
            );
            moveIndex = Math.min(moveIndex, pool.size() - 1);
            this.pool.move(wordIndex, moveIndex);
        } else {
            this.wordIndex = (wordIndex + 1) % this.pool.size();
        }

        this.wordsSinceReorder++;
        if (wordsSinceReorder > Math.pow(pool.size(), REORDER_POWER_SCALE)) {
            this.reorder();
        }
        this.setup();
    }

    private void submit(String submission, Gender gender) {
        List<Meaning> meanings = getWordMeanings();
        boolean isForeign = pool.get(wordIndex).isForeign();
        Meaning match = null;
        for (Meaning meaning : meanings) {
            String translation = isForeign ? meaning.nativeWord : meaning.foreignWord;
            if (compareWords(translation, submission) && meaning.isGender(gender)) {
                match = meaning;
                break;
            }
        }

        if (match == null) {
            if (!submission.isEmpty()) {
                this.wrongAnswer = submission;
                this.wrongAnswer += gender == Gender.NEUTER ? "" : " | " + gender.name().toLowerCase();
            }
            this.showBack();
        } else {
            if (!matches.contains(match)) {
                this.matches.add(match);
            }
            if (isCorrect()) {
                this.showBack();
            } else {
                Toast.makeText(
                        this,
                        matches.size() + " / " + meanings.size(),
                        Toast.LENGTH_SHORT
                ).show();
            }
        }

        this.submissionText.setText("");
    }

    private boolean compareWords(String word, String submission) {
        return cleanWord(word).equals(cleanWord(submission));
    }

    private String cleanWord(String word) {
        word = word.replaceAll("\\(.*\\)", "").trim().toLowerCase();
        if (word.length() > 2) {
            word = word.replaceAll("^to ", "");
        }
        return word.replaceAll(
                "\\s+", ""
        ).replaceAll(
                "[-–—]", ""
        );
    }

    private void reorder() {
        this.reorder(true);
    }

    private void reorder(boolean vibrate) {
        this.pool.forEach(wordWrapper -> {
            wordWrapper.decay(CONFIDENCE_DAILY_DECAY / this.pool.size());
        });
        this.pool.sort(
                Comparator.comparingDouble(w -> getConfidence(w, true))
        );
        this.wordIndex = 0;
        this.wordsSinceReorder = 0;
        this.reorderCount = (reorderCount + 1) % (Long.MAX_VALUE - 1);

        if (vibrate) {
            Vibrator vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && this.vibe != null) {
                    vibrator.vibrate(this.vibe);
                }
            }
        }
    }

    private boolean growPool() {
        WordWrapper newWord = null;
        while (newWord == null) {
            if (debt.isEmpty() || (this.pool.size() % (DEPTH_TO_BREADTH_RATIO + 1)) == 0) {
                if (!this.growDebt()) {
                    return false;
                }
            }
//            newWord = debt.remove((new Random()).nextInt(debt.size()));
            newWord = debt.remove(0);
            List<Meaning> meanings = getWordMeanings(newWord);
            if (!pool.contains(newWord) && !meanings.isEmpty()) {
                newWord.updateModified();
                newWord.attempt(true);  // bump up the confidence so it stays in pool
                for (Meaning meaning : meanings) {
                    toastMeaning(meaning);
                }
                pool.add(newWord);
            } else {
                newWord = null;
            }
        }

        this.reorder(false);
        return true;
    }

    private boolean growDebt() {
        List<String> newForeigns = new ArrayList<>();
        List<String> newNatives = new ArrayList<>();

        if (meaningsReserve.isEmpty()) {
            return false;
        }
//        int newMeaningIndex = (new Random()).nextInt(meaningsReserve.size());
        int newMeaningIndex = 0;
        Meaning newMeaning = meaningsReserve.get(newMeaningIndex);
        meaningsReserve.remove(newMeaningIndex);

        newForeigns.add(newMeaning.foreignWord);
        newNatives.add(newMeaning.nativeWord);
        Set<Meaning> newMeanings = new HashSet<>();

        while (!newForeigns.isEmpty() && !newNatives.isEmpty()) {
            for (String foreignWordString : newForeigns) {
                if (
                        this.debt.containsForeign(foreignWordString) ||
                                this.pool.containsForeign(foreignWordString)
                ) {
                    continue;
                }
                Foreign foreignWord = foreignMap.get(foreignWordString);
                assert foreignWord != null;
                WordWrapper foreignWrapper = new WordWrapper(dao, foreignWord);
                foreignWrapper.updateModified();
                this.debt.add(foreignWrapper);

                List<Meaning> meanings = foreignMeanings.get(foreignWordString);
                assert meanings != null;
                for (Meaning meaning : meanings) {
                    if (meaningsReserve.contains(meaning)) {
                        meaningsReserve.remove(meaning);
                        newMeanings.add(meaning);
                    }
                }
            }

            for (String nativeWordString : newNatives) {
                if (
                        this.debt.containsNative(nativeWordString) ||
                                this.pool.containsNative(nativeWordString)
                ) {
                    continue;
                }
                Native nativeWord = nativeMap.get(nativeWordString);
                assert nativeWord != null;
                WordWrapper nativeWrapper = new WordWrapper(dao, nativeWord);
                nativeWrapper.updateModified();
                this.debt.add(nativeWrapper);

                List<Meaning> meanings = nativeMeanings.get(nativeWordString);
                assert meanings != null;
                for (Meaning meaning : meanings) {
                    if (meaningsReserve.contains(meaning)) {
                        meaningsReserve.remove(meaning);
                        newMeanings.add(meaning);
                    }
                }
            }

            newForeigns.clear();
            newNatives.clear();
            for (Meaning meaning : newMeanings) {
                newForeigns.add(meaning.foreignWord);
                newNatives.add(meaning.nativeWord);
            }
            newMeanings.clear();
        }

        this.debt.sort(Comparator.comparingInt(this::getWordFrequency));
        // straight filth I know, but c'est la vie
        if (this.debt.isEmpty()) {
            return this.growDebt();
        } else {
            return true;
        }
    }

    private void toastMeaning(Meaning meaning) {
        Toast.makeText(
                this,
                meaning.foreignWord + " (" + meaning.getGender().getShortHand() + ") - "
                        + meaning.nativeWord,
                Toast.LENGTH_SHORT
        ).show();
    }

    private Gender getSelectedGender() {
        if (genderGroup.getCheckedRadioButtonId() == R.id.masculine) {
            return Gender.MASCULINE;
        } else if (genderGroup.getCheckedRadioButtonId() == R.id.feminine) {
            return Gender.FEMININE;
        } else {
            return Gender.NEUTER;
        }
    }

    // We use harmonic mean here to weight low confidence words higher
    private double getConfidence() {
        if (this.pool.isEmpty()) {
            return 1;
        }

        double totalInverseConfidence = 0;
        for (WordWrapper word : pool) {
            totalInverseConfidence += (
                    1 / Math.max(getConfidence(word, false), MIN_TO_BIN_THRESHOLD)
            );
        }
        return this.pool.size() / Math.max(totalInverseConfidence, MIN_TO_BIN_THRESHOLD);
    }

    private double getConfidence(WordWrapper word, boolean randomness) {
        double confidence = word.getSuccess();
        if (randomness) {
            long seed = word.getModified() + pool.size() + reorderCount;
            confidence += (new Random(seed)).nextGaussian() *
                    (CONFIDENCE_RANDOMNESS / ((AttemptsHelper.getSuccess(history) * 19) + 1));
        }
        return confidence;
    }

    private List<Meaning> getWordMeanings() {
        return getWordMeanings(true);
    }

    private List<Meaning> getWordMeanings(boolean filtered) {
        WordWrapper word = this.pool.get(wordIndex);
        return getWordMeanings(word, filtered);
    }

    private List<Meaning> getWordMeanings(@NonNull WordWrapper word) {
        return getWordMeanings(word, true);
    }

    private List<Meaning> getWordMeanings(@NonNull WordWrapper word, boolean filtered) {
        if (word.isForeign()) {
            return this.foreignMeanings.get(word.getWord()).stream().filter(
                    meaning -> !filtered || meaning.enabled
            ).collect(Collectors.toList());
        } else {
            return this.nativeMeanings.get(word.getWord()).stream().filter(
                    meaning -> !filtered || meaning.enabled
            ).collect(Collectors.toList());
        }
    }

    private int getWordFrequency(@NonNull WordWrapper word) {
        if (word.isForeign()) {
            return this.foreignFrequencies.get(word.getWord());
        } else {
            return this.nativeFrequencies.get(word.getWord());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (sensorManager != null && accelerometer != null) {
            sensorManager.registerListener(sensorListener, accelerometer, SensorManager.SENSOR_DELAY_NORMAL);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (sensorManager != null) {
            sensorManager.unregisterListener(sensorListener);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ExceptionHandler.interceptExceptions(this);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });
        this.init();
    }
}