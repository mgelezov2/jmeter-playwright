package com.microsoft.playwright.jmeter.samplers

import com.microsoft.playwright.jmeter.BrowserType
import com.microsoft.playwright.jmeter.ui.PlaywrightFileFilter
import org.apache.jmeter.gui.util.VerticalPanel
import org.apache.jmeter.samplers.gui.AbstractSamplerGui
import org.apache.jmeter.testelement.TestElement
import java.awt.BorderLayout
import java.io.File
import javax.swing.*
import javax.swing.filechooser.FileFilter

class PlaywrightTestSamplerGUI : AbstractSamplerGui() {
    private var testDirectoryField: JTextField = JTextField()
    private var configFileField: JTextField = JTextField()
    private var extraOptions: JTextField = JTextField()
    private var workerCount: JSpinner = JSpinner()
    private var timeout: JSpinner = JSpinner()
    private var repeatEach: JSpinner = JSpinner()
    private var grep: JTextField = JTextField()
    private var grepInvert: JTextField = JTextField()
    private var project: JTextField = JTextField()
    private val browser: JComboBox<String> = JComboBox(arrayOf("chromium", "firefox", "webkit", "all"))

    init {
        layout = BorderLayout(0, 5)
        border = makeBorder()
        val box = Box.createVerticalBox()
        box.add(makeTitlePanel())
        add(box, BorderLayout.NORTH)
        init()
    }

    private fun init() {
        // Test directory: a text field plus a modal chooser. An embedded JFileChooser
        // never reports a usable selection (entering a folder clears selectedFile, and
        // DIRECTORIES_ONLY hides every file), which left the property empty at run time.
        testDirectoryField.name = "Playwright.TestDirectory"
        val testDirectoryPanel = pathPanel(
            "Test Directory", testDirectoryField, JFileChooser.DIRECTORIES_ONLY, null,
            "Select the Playwright test directory"
        )

        // Config path
        configFileField.name = "Playwright.configFile"
        val configFilePanel = pathPanel(
            "Playwright Config (optional)", configFileField, JFileChooser.FILES_ONLY,
            PlaywrightFileFilter(), "Select playwright.config.ts"
        )

        // Test directory
        val extraOptionsPanel = JPanel(BorderLayout(5, 0))
        val extraOptionsLabel = JLabel("Extra CLI Options (optional)")
        extraOptionsPanel.add(extraOptionsLabel, BorderLayout.WEST)
        extraOptions.name = "Playwright.extraOptions"
        extraOptionsLabel.labelFor = extraOptions
        extraOptionsPanel.add(extraOptions, BorderLayout.CENTER)

        // timeut
        val timeoutPanel = JPanel(BorderLayout(5, 0))
        val timeoutLabel = JLabel("Timeout (optional)")
        timeoutPanel.add(timeoutLabel, BorderLayout.WEST)
        timeout.name = "Playwright.timeout"
        timeoutLabel.labelFor = timeout
        timeoutPanel.add(timeout, BorderLayout.CENTER)

        // worker count
        val workerCountPanel = JPanel(BorderLayout(5, 0))
        val workerCountLabel = JLabel("Worker Count (optional)")
        workerCountPanel.add(workerCountLabel, BorderLayout.WEST)
        workerCount.name = "Playwright.workerCount"
        workerCountLabel.labelFor = workerCount
        workerCountPanel.add(workerCount, BorderLayout.CENTER)

        // repeat each
        val repeatEachPanel = JPanel(BorderLayout(5, 0))
        val repeatEachLabel = JLabel("Repeat Each Test (optional)")
        repeatEachPanel.add(repeatEachLabel, BorderLayout.WEST)
        repeatEach.name = "Playwright.repeatEach"
        repeatEachLabel.labelFor = repeatEach
        repeatEachPanel.add(repeatEach, BorderLayout.CENTER)

        // grep
        val grepPanel = JPanel(BorderLayout(5, 0))
        val grepLabel = JLabel("Test Filter (optional)")
        grepPanel.add(grepLabel, BorderLayout.WEST)
        grep.name = "Playwright.grep"
        grepLabel.labelFor = grep
        grepPanel.add(grep, BorderLayout.CENTER)

        // grep invert
        val grepInvertPanel = JPanel(BorderLayout(5, 0))
        val grepInvertLabel = JLabel("Inverted Test Filter (optional)")
        grepInvertPanel.add(grepInvertLabel, BorderLayout.WEST)
        grepInvert.name = "Playwright.grepInvert"
        grepInvertLabel.labelFor = grepInvert
        grepInvertPanel.add(grepInvert, BorderLayout.CENTER)

        // browser: Playwright cannot be told a browser once the config declares projects,
        // so chromium-only is enforced by the sampler rather than by the config.
        val browserPanel = JPanel(BorderLayout(5, 0))
        val browserLabel = JLabel("Browser")
        browserPanel.add(browserLabel, BorderLayout.WEST)
        browser.name = "Playwright.browser"
        browserLabel.labelFor = browser
        browser.toolTipText =
            "chromium (default) runs only the chromium engine; all runs every project in the config"
        browserPanel.add(browser, BorderLayout.CENTER)

        // project name
        val projectPanel = JPanel(BorderLayout(5, 0))
        val projectLabel = JLabel("Project Name (optional)")
        projectPanel.add(projectLabel, BorderLayout.WEST)
        project.name = "Playwright.project"
        projectLabel.labelFor = project
        projectPanel.add(project, BorderLayout.CENTER)

        val integrationPanel = VerticalPanel()
        integrationPanel.add(testDirectoryPanel)
        integrationPanel.add(configFilePanel)
        integrationPanel.add(workerCountPanel)
        integrationPanel.add(repeatEachPanel)
        integrationPanel.add(grepPanel)
        integrationPanel.add(grepInvertPanel)
        integrationPanel.add(browserPanel)
        integrationPanel.add(projectPanel)
        integrationPanel.add(extraOptionsPanel)

        add(integrationPanel, BorderLayout.CENTER)
    }

    private fun pathPanel(
        label: String,
        field: JTextField,
        mode: Int,
        filter: FileFilter?,
        title: String
    ): JPanel {
        val panel = JPanel(BorderLayout(5, 0))
        panel.add(JLabel(label), BorderLayout.WEST)
        val row = JPanel(BorderLayout(5, 0))
        row.add(field, BorderLayout.CENTER)
        val browse = JButton("Browse...")
        browse.addActionListener { choose(field, mode, filter, title) }
        row.add(browse, BorderLayout.EAST)
        panel.add(row, BorderLayout.CENTER)
        return panel
    }

    private fun choose(field: JTextField, mode: Int, filter: FileFilter?, title: String) {
        val chooser = JFileChooser()
        chooser.dialogTitle = title
        chooser.fileSelectionMode = mode
        if (filter != null) chooser.fileFilter = filter
        val current = field.text.trim()
        if (current.isNotEmpty()) {
            val file = File(current)
            chooser.currentDirectory = if (file.isDirectory) file else file.parentFile
            if (!file.isDirectory) chooser.selectedFile = file
        }
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            field.text = chooser.selectedFile?.absolutePath ?: ""
        }
    }

    override fun getLabelResource(): String {
        return "Playwright Test Sampler"
    }

    override fun getStaticLabel(): String {
        return labelResource
    }

    override fun createTestElement(): TestElement {
        val threadGroup = PlaywrightTestSampler()
        modifyTestElement(threadGroup)
        return threadGroup
    }

    override fun modifyTestElement(element: TestElement) {
        super.configureTestElement(element)
        if (element is PlaywrightTestSampler) {
            element.testDirectory = testDirectoryField.text.trim().takeIf { it.isNotEmpty() }?.let { File(it) }
            element.configFile = configFileField.text.trim().takeIf { it.isNotEmpty() }?.let { File(it) }
            element.workerCount = workerCount.value as Int
            element.timeout = timeout.value as Int
            element.repeatEach = repeatEach.value as Int
            element.extraOptions = extraOptions.text
            element.grep = grep.text
            element.grepInvert = grepInvert.text
            element.project = project.text
            element.browser = browser.selectedItem as String? ?: "chromium"
        }
    }

    override fun configure(element: TestElement) {
        super.configure(element)
        if (element is PlaywrightTestSampler) {
            testDirectoryField.text = element.testDirectory?.absolutePath ?: ""
            configFileField.text = element.configFile?.absolutePath ?: ""
            timeout.value = element.timeout
            repeatEach.value = element.repeatEach
            workerCount.value = element.workerCount
            extraOptions.text = element.extraOptions
            grep.text = element.grep
            grepInvert.text = element.grepInvert
            project.text = element.project
            browser.selectedItem = element.browser
        }
    }
}
