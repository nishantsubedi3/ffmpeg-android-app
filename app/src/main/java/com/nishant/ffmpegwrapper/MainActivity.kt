package com.nishant.ffmpegwrapper

import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                    ) {
                        FFmpegRunnerScreen(
                            onShowToast = { msg -> Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun FFmpegRunnerScreen(
    onShowToast: (String) -> Unit
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val coroutineScope = rememberCoroutineScope()

    var inputUri by remember { mutableStateOf<Uri?>(null) }
    var outputUri by remember { mutableStateOf<Uri?>(null) }
    var defaultOutputName by remember { mutableStateOf("output") }
    var inputFlags by remember { mutableStateOf("") }
    var outputFlags by remember { mutableStateOf("") }

    var logs by remember { mutableStateOf("") }
    var progressVal by remember { mutableFloatStateOf(0f) }
    var isRunning by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("Idle") }

    val logScrollState = rememberScrollState()

    LaunchedEffect(logs) {
        logScrollState.animateScrollTo(logScrollState.maxValue)
    }

    fun getFileName(uri: Uri, defaultName: String): String {
        var name = defaultName
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIndex != -1 && cursor.moveToFirst()) {
                name = cursor.getString(nameIndex)
            }
        }
        return name
    }

    fun getFileNameWithoutExtension(fileName: String): String {
        val lastDot = fileName.lastIndexOf('.')
        return if (lastDot > 0) fileName.substring(0, lastDot) else fileName
    }

    fun getFileExtension(fileName: String): String {
        val lastDot = fileName.lastIndexOf('.')
        return if (lastDot != -1 && lastDot < fileName.length - 1) {
            fileName.substring(lastDot + 1)
        } else {
            ""
        }
    }

    val inputPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            inputUri = uri
            val inName = getFileName(uri, "input_media")
            defaultOutputName = getFileNameWithoutExtension(inName)
        }
    }

    val outputPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        if (uri != null) {
            outputUri = uri
        }
    }

    fun appendLog(line: String) {
        logs += "$line\n"
    }

    fun resetAll() {
        inputUri = null
        outputUri = null
        defaultOutputName = "output"
        inputFlags = ""
        outputFlags = ""
        logs = ""
        progressVal = 0f
        isRunning = false
        statusMessage = "Idle"
    }

    fun startProcessing() {
        val inUri = inputUri
        val outUri = outputUri

        if (inUri == null || outUri == null) {
            onShowToast("Please select both input and output paths first.")
            return
        }

        isRunning = true
        progressVal = 0f
        statusMessage = "Copying file to app cache..."
        logs = ""

        coroutineScope.launch(Dispatchers.IO) {
            try {
                val rawInName = getFileName(inUri, "input_media")
                val rawOutName = getFileName(outUri, "output_media")

                val inExt = getFileExtension(rawInName)
                val outExt = getFileExtension(rawOutName)

                val tempInputName = if (inExt.isNotEmpty()) "input_cache.$inExt" else "input_cache"
                val tempOutputName = if (outExt.isNotEmpty()) "output_cache.$outExt" else "output_cache"

                val tempInput = File(context.cacheDir, tempInputName)
                val tempOutput = File(context.cacheDir, tempOutputName)

                if (tempInput.exists()) tempInput.delete()
                if (tempOutput.exists()) tempOutput.delete()

                val bytesCopied = context.contentResolver.openInputStream(inUri)?.use { input ->
                    FileOutputStream(tempInput).use { output ->
                        input.copyTo(output)
                    }
                } ?: 0L

                if (bytesCopied == 0L || !tempInput.exists()) {
                    throw Exception("Failed to copy file to cache (0 bytes read).")
                }

                val inArgs = inputFlags.trim().split("\\s+".toRegex()).filter { it.isNotEmpty() }
                val outArgs = outputFlags.trim().split("\\s+".toRegex()).filter { it.isNotEmpty() }

                val cmdList = mutableListOf("-y")
                if (inArgs.isNotEmpty()) {
                    cmdList.addAll(inArgs)
                }
                cmdList.add("-i")
                cmdList.add(tempInput.absolutePath)
                if (outArgs.isNotEmpty()) {
                    cmdList.addAll(outArgs)
                }
                cmdList.add(tempOutput.absolutePath)

                val fullCommandString = cmdList.joinToString(" ")

                withContext(Dispatchers.Main) {
                    statusMessage = "Running FFmpeg..."
                }

                FFmpegKit.executeAsync(
                    fullCommandString,
                    { session ->
                        val returnCode = session.returnCode
                        if (ReturnCode.isSuccess(returnCode)) {
                            coroutineScope.launch(Dispatchers.IO) {
                                try {
                                    context.contentResolver.openOutputStream(outUri)?.use { outStream ->
                                        tempOutput.inputStream().use { inStream ->
                                            inStream.copyTo(outStream)
                                        }
                                    }
                                    withContext(Dispatchers.Main) {
                                        isRunning = false
                                        statusMessage = "Completed successfully!"
                                        onShowToast("Conversion finished!")
                                    }
                                } catch (e: Exception) {
                                    withContext(Dispatchers.Main) {
                                        isRunning = false
                                        statusMessage = "Write error"
                                    }
                                } finally {
                                    tempInput.delete()
                                    tempOutput.delete()
                                }
                            }
                        } else {
                            coroutineScope.launch(Dispatchers.Main) {
                                isRunning = false
                                statusMessage = "Execution failed"
                                tempInput.delete()
                                tempOutput.delete()
                            }
                        }
                    },
                    { log ->
                        coroutineScope.launch(Dispatchers.Main) {
                            appendLog(log.message)
                        }
                    },
                    { _ -> }
                )
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isRunning = false
                    statusMessage = "Error"
                }
            }
        }
    }

    if (isLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ControlsContent(
                    isRunning = isRunning,
                    inputUri = inputUri,
                    outputUri = outputUri,
                    inputFlags = inputFlags,
                    outputFlags = outputFlags,
                    statusMessage = statusMessage,
                    progressVal = progressVal,
                    onInputFlagsChange = { inputFlags = it },
                    onOutputFlagsChange = { outputFlags = it },
                    onPickInput = { inputPickerLauncher.launch(arrayOf("*/*")) },
                    onPickOutput = { outputPickerLauncher.launch(defaultOutputName) },
                    onRun = { startProcessing() }
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                LogContent(
                    logs = logs,
                    logScrollState = logScrollState,
                    onClear = { resetAll() },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ControlsContent(
                isRunning = isRunning,
                inputUri = inputUri,
                outputUri = outputUri,
                inputFlags = inputFlags,
                outputFlags = outputFlags,
                statusMessage = statusMessage,
                progressVal = progressVal,
                onInputFlagsChange = { inputFlags = it },
                onOutputFlagsChange = { outputFlags = it },
                onPickInput = { inputPickerLauncher.launch(arrayOf("*/*")) },
                onPickOutput = { outputPickerLauncher.launch(defaultOutputName) },
                onRun = { startProcessing() }
            )

            LogContent(
                logs = logs,
                logScrollState = logScrollState,
                onClear = { resetAll() },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }
    }
}

@Composable
private fun ControlsContent(
    isRunning: Boolean,
    inputUri: Uri?,
    outputUri: Uri?,
    inputFlags: String,
    outputFlags: String,
    statusMessage: String,
    progressVal: Float,
    onInputFlagsChange: (String) -> Unit,
    onOutputFlagsChange: (String) -> Unit,
    onPickInput: () -> Unit,
    onPickOutput: () -> Unit,
    onRun: () -> Unit
) {
    Text(
        text = "FFmpeg Android",
        style = MaterialTheme.typography.headlineSmall
    )

    Spacer(modifier = Modifier.height(8.dp))

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Button(
            onClick = onPickInput,
            enabled = !isRunning
        ) {
            Text("INPUT FILE")
        }
        Spacer(modifier = Modifier.width(50.dp))
        Button(
            onClick = onPickOutput,
            enabled = !isRunning
        ) {
            Text("OUTPUT FILE")
        }
    }

    Spacer(modifier = Modifier.height(10.dp))

    Text(
        text = inputUri?.lastPathSegment ?: "None",
        style = MaterialTheme.typography.labelLarge
    )
    Text(
        text = "↓",
        style = MaterialTheme.typography.labelLarge
    )
    Text(
        text = outputUri?.lastPathSegment ?: "None",
        style = MaterialTheme.typography.labelLarge
    )

    Spacer(modifier = Modifier.height(8.dp))

    OutlinedTextField(
        value = inputFlags,
        onValueChange = onInputFlagsChange,
        label = { Text("Input Flags (Before -i)") },
        modifier = Modifier.fillMaxWidth(),
        enabled = !isRunning
    )

    Spacer(modifier = Modifier.height(4.dp))

    OutlinedTextField(
        value = outputFlags,
        onValueChange = onOutputFlagsChange,
        label = { Text("Output Flags (After -i)") },
        modifier = Modifier.fillMaxWidth(),
        enabled = !isRunning
    )

    Spacer(modifier = Modifier.height(8.dp))

    if (isRunning) {
        LinearProgressIndicator(
            progress = { progressVal / 100f },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(4.dp))
    }

    Button(
        onClick = onRun,
        modifier = Modifier.fillMaxWidth(),
        enabled = !isRunning && inputUri != null && outputUri != null
    ) {
        Text(if (isRunning) "Processing the file..." else "Run FFmpeg")
    }

    Spacer(modifier = Modifier.height(4.dp))

    Text(
        text = "Status: $statusMessage",
        style = MaterialTheme.typography.labelLarge
    )
}

@Composable
private fun LogContent(
    logs: String,
    logScrollState: androidx.compose.foundation.ScrollState,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Output Logs",
                style = MaterialTheme.typography.titleMedium
            )
            TextButton(onClick = onClear) {
                Text("CLEAN")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.Black)
                .padding(8.dp)
                .verticalScroll(logScrollState)
        ) {
            Text(
                text = logs,
                color = Color.Green,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}