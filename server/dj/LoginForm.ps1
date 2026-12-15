function Show-OrpheusLogin {
    try {
        if (-not ('Orpheus.Native' -as [type])) {
            Add-Type -Namespace 'Orpheus' -Name 'Native' -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("user32.dll")]
public static extern bool SetProcessDPIAware();

[System.Runtime.InteropServices.DllImport("user32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode)]
public static extern System.IntPtr SendMessage(System.IntPtr hWnd, int msg, System.IntPtr wParam, string lParam);
'@
        }

        [void][Orpheus.Native]::SetProcessDPIAware()
    }
    catch {
    }

    try {
        $null = Add-Type -AssemblyName System.Windows.Forms -ErrorAction Stop
        $null = Add-Type -AssemblyName System.Drawing -ErrorAction Stop
        [void][System.Windows.Forms.Application]::EnableVisualStyles()
    }
    catch {
        return 'ERROR'
    }

    $bg = [System.Drawing.Color]::FromArgb(10, 9, 14)
    $surface = [System.Drawing.Color]::FromArgb(21, 19, 28)
    $card = [System.Drawing.Color]::FromArgb(26, 23, 35)
    $field = [System.Drawing.Color]::FromArgb(34, 30, 45)
    $divider = [System.Drawing.Color]::FromArgb(30, 26, 40)
    $textColor = [System.Drawing.Color]::FromArgb(247, 248, 252)
    $muted = [System.Drawing.Color]::FromArgb(160, 154, 176)
    $accent = [System.Drawing.Color]::FromArgb(255, 79, 109)
    $accentHot = [System.Drawing.Color]::FromArgb(255, 107, 133)
    $accentDown = [System.Drawing.Color]::FromArgb(226, 62, 90)
    $onAccent = [System.Drawing.Color]::FromArgb(18, 7, 11)
    $okColor = [System.Drawing.Color]::FromArgb(74, 222, 128)
    $warnColor = [System.Drawing.Color]::FromArgb(245, 165, 36)
    $badColor = [System.Drawing.Color]::FromArgb(255, 92, 119)

    $fontKicker = New-Object -TypeName System.Drawing.Font -ArgumentList 'Segoe UI', 8.25, ([System.Drawing.FontStyle]::Bold)
    $fontTitle = New-Object -TypeName System.Drawing.Font -ArgumentList 'Segoe UI', 14.0, ([System.Drawing.FontStyle]::Bold)
    $fontBody = New-Object -TypeName System.Drawing.Font -ArgumentList 'Segoe UI', 9.0, ([System.Drawing.FontStyle]::Regular)
    $fontSmall = New-Object -TypeName System.Drawing.Font -ArgumentList 'Segoe UI', 8.25, ([System.Drawing.FontStyle]::Regular)
    $fontStep = New-Object -TypeName System.Drawing.Font -ArgumentList 'Segoe UI', 8.75, ([System.Drawing.FontStyle]::Regular)
    $fontLink = New-Object -TypeName System.Drawing.Font -ArgumentList 'Segoe UI', 8.75, ([System.Drawing.FontStyle]::Regular)
    $fontBtn = New-Object -TypeName System.Drawing.Font -ArgumentList 'Segoe UI', 9.0, ([System.Drawing.FontStyle]::Bold)
    $fontInput = New-Object -TypeName System.Drawing.Font -ArgumentList 'Consolas', 10.5, ([System.Drawing.FontStyle]::Regular)

    $form = New-Object -TypeName System.Windows.Forms.Form
    $form.Text = 'Orpheus DJ — ListenBrainz'
    $form.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::None
    $form.StartPosition = [System.Windows.Forms.FormStartPosition]::CenterScreen
    $form.BackColor = $bg
    $form.ForeColor = $textColor
    $form.Font = $fontBody
    $form.ClientSize = New-Object -TypeName System.Drawing.Size -ArgumentList 468, 392

    $form.MaximizeBox = $false
    $form.MinimizeBox = $false
    $form.KeyPreview = $true

    $header = New-Object -TypeName System.Windows.Forms.Panel
    $header.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 0, 0
    $header.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 468, 58
    $header.BackColor = $bg
    $form.Controls.Add($header)

    $kicker = New-Object -TypeName System.Windows.Forms.Label
    $kicker.Text = 'ORPHEUS DJ · LISTENBRAINZ'
    $kicker.Font = $fontKicker
    $kicker.ForeColor = $accent
    $kicker.BackColor = $bg
    $kicker.AutoSize = $false
    $kicker.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 22, 12
    $kicker.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 300, 14
    $header.Controls.Add($kicker)

    $title = New-Object -TypeName System.Windows.Forms.Label
    $title.Text = 'Подключение аккаунта'
    $title.Font = $fontTitle
    $title.ForeColor = $textColor
    $title.BackColor = $bg
    $title.AutoSize = $false
    $title.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 22, 26
    $title.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 380, 28
    $header.Controls.Add($title)

    $closeBtn = New-Object -TypeName System.Windows.Forms.Label
    $closeBtn.Text = '×'
    $closeBtn.Font = New-Object -TypeName System.Drawing.Font -ArgumentList 'Segoe UI', 10.5, ([System.Drawing.FontStyle]::Regular)
    $closeBtn.ForeColor = $muted
    $closeBtn.BackColor = $bg
    $closeBtn.AutoSize = $false
    $closeBtn.TextAlign = [System.Drawing.ContentAlignment]::MiddleCenter
    $closeBtn.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 422, 12
    $closeBtn.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 24, 24
    $closeBtn.Cursor = [System.Windows.Forms.Cursors]::Hand
    $header.Controls.Add($closeBtn)

    $subtitle = New-Object -TypeName System.Windows.Forms.Label
    $subtitle.Text = 'Для поиска треков в ListenBrainz нужен User Token.'
    $subtitle.Font = $fontBody
    $subtitle.ForeColor = $muted
    $subtitle.BackColor = $bg
    $subtitle.AutoSize = $false
    $subtitle.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 22, 64
    $subtitle.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 424, 30
    $form.Controls.Add($subtitle)

    $steps = New-Object -TypeName System.Windows.Forms.Panel
    $steps.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 22, 102
    $steps.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 424, 108
    $steps.BackColor = $card
    $form.Controls.Add($steps)

    $stepBar = New-Object -TypeName System.Windows.Forms.Panel
    $stepBar.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 0, 0
    $stepBar.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 3, 108
    $stepBar.BackColor = $accent
    $steps.Controls.Add($stepBar)

    $stepOne = New-Object -TypeName System.Windows.Forms.Label
    $stepOne.Text = '1. Откройте страницу настроек ListenBrainz.'
    $stepOne.Font = $fontStep
    $stepOne.ForeColor = $textColor
    $stepOne.BackColor = $card
    $stepOne.AutoSize = $false
    $stepOne.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 14, 12
    $stepOne.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 396, 16
    $steps.Controls.Add($stepOne)

    $settingsLink = New-Object -TypeName System.Windows.Forms.LinkLabel
    $settingsLink.Text = 'Открыть listenbrainz.org/settings в браузере →'
    $settingsLink.Font = $fontLink
    $settingsLink.LinkColor = $accent
    $settingsLink.ActiveLinkColor = $accentHot
    $settingsLink.VisitedLinkColor = $accent
    $settingsLink.LinkBehavior = [System.Windows.Forms.LinkBehavior]::HoverUnderline
    $settingsLink.BackColor = $card
    $settingsLink.AutoSize = $false
    $settingsLink.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 14, 32
    $settingsLink.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 320, 18
    $settingsLink.Cursor = [System.Windows.Forms.Cursors]::Hand
    $steps.Controls.Add($settingsLink)

    $stepTwo = New-Object -TypeName System.Windows.Forms.Label
    $stepTwo.Text = '2. Скопируйте User Token — это не пароль.'
    $stepTwo.Font = $fontStep
    $stepTwo.ForeColor = $textColor
    $stepTwo.BackColor = $card
    $stepTwo.AutoSize = $false
    $stepTwo.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 14, 58
    $stepTwo.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 396, 16
    $steps.Controls.Add($stepTwo)

    $stepThree = New-Object -TypeName System.Windows.Forms.Label
    $stepThree.Text = '3. Вставьте токен ниже и нажмите «Подключить».'
    $stepThree.Font = $fontStep
    $stepThree.ForeColor = $muted
    $stepThree.BackColor = $card
    $stepThree.AutoSize = $false
    $stepThree.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 14, 78
    $stepThree.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 396, 16
    $steps.Controls.Add($stepThree)

    $tokenCaption = New-Object -TypeName System.Windows.Forms.Label
    $tokenCaption.Text = 'USER TOKEN'
    $tokenCaption.Font = $fontKicker
    $tokenCaption.ForeColor = $muted
    $tokenCaption.BackColor = $bg
    $tokenCaption.AutoSize = $false
    $tokenCaption.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 22, 220
    $tokenCaption.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 200, 14
    $form.Controls.Add($tokenCaption)

    $inputPanel = New-Object -TypeName System.Windows.Forms.Panel
    $inputPanel.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 22, 238
    $inputPanel.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 326, 36
    $inputPanel.BackColor = $field
    $form.Controls.Add($inputPanel)

    $tokenBox = New-Object -TypeName System.Windows.Forms.TextBox
    $tokenBox.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 10, 8
    $tokenBox.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 306, 22
    $tokenBox.BorderStyle = [System.Windows.Forms.BorderStyle]::None
    $tokenBox.BackColor = $field
    $tokenBox.ForeColor = $textColor
    $tokenBox.Font = $fontInput
    $tokenBox.UseSystemPasswordChar = $true
    $tokenBox.MaxLength = 256
    $inputPanel.Controls.Add($tokenBox)

    $focusBar = New-Object -TypeName System.Windows.Forms.Panel
    $focusBar.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 0, 34
    $focusBar.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 326, 2
    $focusBar.BackColor = $accent
    $focusBar.Visible = $false
    $inputPanel.Controls.Add($focusBar)

    $showToggle = New-Object -TypeName System.Windows.Forms.CheckBox
    $showToggle.Text = 'Показать'
    $showToggle.Font = $fontSmall
    $showToggle.ForeColor = $muted
    $showToggle.BackColor = $bg
    $showToggle.AutoSize = $false
    $showToggle.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
    $showToggle.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 360, 248
    $showToggle.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 86, 20
    $showToggle.Cursor = [System.Windows.Forms.Cursors]::Hand
    $form.Controls.Add($showToggle)

    $feedback = New-Object -TypeName System.Windows.Forms.Label
    $feedback.Text = 'Статус: проверяем сохранённый токен…'
    $feedback.Font = $fontSmall
    $feedback.ForeColor = $muted
    $feedback.BackColor = $bg
    $feedback.AutoSize = $false
    $feedback.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 22, 284
    $feedback.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 424, 40
    $feedback.TextAlign = [System.Drawing.ContentAlignment]::TopLeft
    $form.Controls.Add($feedback)

    $statusBtn = New-Object -TypeName System.Windows.Forms.Button
    $statusBtn.Text = 'Проверить статус'
    $statusBtn.Font = $fontBtn
    $statusBtn.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 158, 340
    $statusBtn.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 148, 36
    $statusBtn.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
    $statusBtn.FlatAppearance.BorderSize = 1
    $statusBtn.FlatAppearance.BorderColor = $divider
    $statusBtn.FlatAppearance.MouseOverBackColor = $field
    $statusBtn.FlatAppearance.MouseDownBackColor = $surface
    $statusBtn.BackColor = $surface
    $statusBtn.ForeColor = $textColor
    $statusBtn.UseVisualStyleBackColor = $false
    $statusBtn.Cursor = [System.Windows.Forms.Cursors]::Hand
    $form.Controls.Add($statusBtn)

    $connectBtn = New-Object -TypeName System.Windows.Forms.Button
    $connectBtn.Text = 'Подключить'
    $connectBtn.Font = $fontBtn
    $connectBtn.Location = New-Object -TypeName System.Drawing.Point -ArgumentList 314, 340
    $connectBtn.Size = New-Object -TypeName System.Drawing.Size -ArgumentList 132, 36
    $connectBtn.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
    $connectBtn.FlatAppearance.BorderSize = 0
    $connectBtn.FlatAppearance.MouseOverBackColor = $accentHot
    $connectBtn.FlatAppearance.MouseDownBackColor = $accentDown
    $connectBtn.BackColor = $accent
    $connectBtn.ForeColor = $onAccent
    $connectBtn.UseVisualStyleBackColor = $false
    $connectBtn.Cursor = [System.Windows.Forms.Cursors]::Hand
    $form.Controls.Add($connectBtn)

    $ui = @{
        Busy = $false
        Result = 'EMPTY'
        Drag = $false
        DragX = 0
        DragY = 0
    }

    function Set-OrpheusBusy {
        param([bool]$Busy)

        $ui.Busy = $Busy
        $connectBtn.Enabled = -not $Busy
        $statusBtn.Enabled = -not $Busy
        $tokenBox.Enabled = -not $Busy
        $showToggle.Enabled = -not $Busy
        $settingsLink.Enabled = -not $Busy

        if ($Busy) {
            $connectBtn.Text = 'Подключение…'
            $statusBtn.Text = 'Проверка…'
            $feedback.ForeColor = $muted
            $feedback.Text = 'Проверяем токен…'
        }
        else {
            $connectBtn.Text = 'Подключить'
            $statusBtn.Text = 'Проверить статус'
        }

        $form.UseWaitCursor = $Busy
        [void][System.Windows.Forms.Application]::DoEvents()
    }

    function Set-OrpheusFeedback {
        param([string]$Code, [bool]$ForStatus)

        $message = ''
        $tone = $muted

        if ($ForStatus) {
            switch ($Code) {
                'READY' {
                    $message = '● Подключено: сохранённый токен активен.'
                    $tone = $okColor
                }
                'EMPTY' {
                    $message = '● Токен не сохранён. Вставьте User Token и нажмите «Подключить».'
                }
                'INVALID' {
                    $message = '● Сохранённый токен отклонён. Вставьте новый User Token.'
                    $tone = $badColor
                }
                'OFFLINE' {
                    $message = '● Нет связи с ListenBrainz. Проверьте интернет и повторите.'
                    $tone = $warnColor
                }
                default {
                    $message = '● Статус получить не удалось. Повторите проверку позже.'
                    $tone = $badColor
                }
            }
        }
        else {
            switch ($Code) {
                'READY' {
                    $message = '✓ Токен проверен. ListenBrainz подключён — можно закрыть окно.'
                    $tone = $okColor
                }
                'EMPTY' {
                    $message = 'Вставьте User Token из настроек и нажмите «Подключить».'
                    $tone = $warnColor
                }
                'INVALID' {
                    $message = '× Токен не подошёл. Нужен User Token, а не пароль.'
                    $tone = $badColor
                }
                'OFFLINE' {
                    $message = 'Нет связи с ListenBrainz. Проверьте интернет и повторите.'
                    $tone = $warnColor
                }
                'NEEDTOKEN' {
                    $message = 'Сначала вставьте User Token со страницы настроек ListenBrainz.'
                    $tone = $warnColor
                }
                default {
                    $message = '× Не удалось проверить токен. Повторите попытку позже.'
                    $tone = $badColor
                }
            }
        }

        $feedback.ForeColor = $tone
        $feedback.Text = $message
    }

    function Resolve-OrpheusOutcome {
        param($Raw)

        $value = $Raw
        if ($null -eq $value) {
            return 'ERROR'
        }
        if ($value -is [System.Array]) {
            $strings = @()
            foreach ($item in $value) {
                if ($null -ne $item -and $item -is [string]) {
                    $strings += $item
                }
            }
            if ($strings.Count -eq 0) {
                return 'ERROR'
            }
            $value = $strings[$strings.Count - 1]
        }
        if (-not ($value -is [string])) {
            return 'ERROR'
        }

        $code = ([string]$value).Trim().ToUpperInvariant()
        if ($code.StartsWith('READY')) {
            return 'READY'
        }
        if ($code.StartsWith('EMPTY')) {
            return 'EMPTY'
        }
        if ($code.StartsWith('INVALID')) {
            return 'INVALID'
        }
        if ($code.StartsWith('OFFLINE')) {
            return 'OFFLINE'
        }
        return 'ERROR'
    }

    function Open-OrpheusSettingsPage {
        try {
            [void](Start-Process -FilePath 'https://listenbrainz.org/settings/')
        }
        catch {
            $feedback.ForeColor = $warnColor
            $feedback.Text = 'Не удалось открыть браузер. Откройте listenbrainz.org/settings вручную.'
        }
    }

    function Invoke-OrpheusStatusCheck {
        if ($ui.Busy) {
            return
        }

        Set-OrpheusBusy -Busy $true

        $raw = 'ERROR'
        try {
            $raw = Invoke-OrpheusAccount
        }
        catch {
            $raw = 'ERROR'
        }

        $code = Resolve-OrpheusOutcome -Raw $raw
        $ui.Result = $code

        Set-OrpheusBusy -Busy $false
        Set-OrpheusFeedback -Code $code -ForStatus $true
    }

    function Invoke-OrpheusConnect {
        if ($ui.Busy) {
            return
        }

        $token = $tokenBox.Text
        if ([string]::IsNullOrWhiteSpace($token)) {
            Set-OrpheusFeedback -Code 'NEEDTOKEN' -ForStatus $false
            [void]$tokenBox.Focus()
            return
        }

        $token = $token.Trim()
        Set-OrpheusBusy -Busy $true

        $raw = 'ERROR'
        try {
            $raw = Invoke-OrpheusAccount -Token $token
        }
        catch {
            $raw = 'ERROR'
        }

        $token = $null
        $tokenBox.Clear()

        $code = Resolve-OrpheusOutcome -Raw $raw
        $ui.Result = $code

        Set-OrpheusBusy -Busy $false
        Set-OrpheusFeedback -Code $code -ForStatus $false

        if ($code -eq 'READY') {
            $connectBtn.Text = 'Подключено'
        }
    }

    $connectBtn.Add_Click({
            param($sender, $eventArgs)
            if (-not $ui.Busy) {
                Invoke-OrpheusConnect
            }
        })

    $statusBtn.Add_Click({
            param($sender, $eventArgs)
            if (-not $ui.Busy) {
                Invoke-OrpheusStatusCheck
            }
        })

    $settingsLink.Add_LinkClicked({
            param($sender, $eventArgs)
            if (-not $ui.Busy) {
                Open-OrpheusSettingsPage
            }
        })

    $closeBtn.Add_Click({
            param($sender, $eventArgs)
            $form.Close()
        })

    $closeBtn.Add_MouseEnter({
            param($sender, $eventArgs)
            $closeBtn.ForeColor = $accent
        })

    $closeBtn.Add_MouseLeave({
            param($sender, $eventArgs)
            $closeBtn.ForeColor = $muted
        })

    $tokenBox.Add_Enter({
            param($sender, $eventArgs)
            $focusBar.Visible = $true
        })

    $tokenBox.Add_Leave({
            param($sender, $eventArgs)
            $focusBar.Visible = $false
        })

    $tokenBox.Add_KeyDown({
            param($sender, $eventArgs)
            if ($eventArgs.KeyCode -eq [System.Windows.Forms.Keys]::Enter) {
                $eventArgs.SuppressKeyPress = $true
                if (-not $ui.Busy) {
                    Invoke-OrpheusConnect
                }
            }
        })

    $tokenBox.Add_TextChanged({
            param($sender, $eventArgs)
            if (-not $ui.Busy -and $connectBtn.Text -ne 'Подключить') {
                $connectBtn.Text = 'Подключить'
            }
        })

    $showToggle.Add_CheckedChanged({
            param($sender, $eventArgs)
            if ($ui.Busy) {
                return
            }
            $tokenBox.UseSystemPasswordChar = -not $showToggle.Checked
            [void]$tokenBox.Focus()
        })

    $header.Add_MouseDown({
            param($sender, $eventArgs)
            if ($eventArgs.Button -eq [System.Windows.Forms.MouseButtons]::Left) {
                $ui.Drag = $true
                $ui.DragX = [System.Windows.Forms.Cursor]::Position.X - $form.Left
                $ui.DragY = [System.Windows.Forms.Cursor]::Position.Y - $form.Top
            }
        })

    $header.Add_MouseMove({
            param($sender, $eventArgs)
            if ($ui.Drag) {
                $form.Location = New-Object -TypeName System.Drawing.Point -ArgumentList ([System.Windows.Forms.Cursor]::Position.X - $ui.DragX), ([System.Windows.Forms.Cursor]::Position.Y - $ui.DragY)
            }
        })

    $header.Add_MouseUp({
            param($sender, $eventArgs)
            $ui.Drag = $false
        })

    $form.Add_KeyDown({
            param($sender, $eventArgs)
            if ($eventArgs.KeyCode -eq [System.Windows.Forms.Keys]::Escape) {
                $eventArgs.SuppressKeyPress = $true
                $form.Close()
            }
        })

    $form.AutoScaleDimensions = New-Object -TypeName System.Drawing.SizeF -ArgumentList 96, 96
    $form.AutoScaleMode = [System.Windows.Forms.AutoScaleMode]::Dpi
    $form.Add_Load({
            param($sender, $eventArgs)

            try {
                $scale = 1.0
                try {
                    $scale = $form.DeviceDpi / 96.0
                }
                catch {
                    $scale = 1.0
                }

                $radius = [int](14 * $scale)
                if ($radius -lt 1) {
                    $radius = 1
                }

                $width = $form.ClientSize.Width
                $height = $form.ClientSize.Height
                $diameter = $radius * 2

                $path = New-Object -TypeName System.Drawing.Drawing2D.GraphicsPath
                $path.AddArc(0, 0, $diameter, $diameter, 180, 90)
                $path.AddArc($width - $diameter, 0, $diameter, $diameter, 270, 90)
                $path.AddArc($width - $diameter, $height - $diameter, $diameter, $diameter, 0, 90)
                $path.AddArc(0, $height - $diameter, $diameter, $diameter, 90, 90)
                $path.CloseFigure()

                if ($null -ne $form.Region) {
                    $form.Region.Dispose()
                }
                $form.Region = New-Object -TypeName System.Drawing.Region -ArgumentList $path
                $path.Dispose()
            }
            catch {
            }
        })

    $form.Add_Shown({
            param($sender, $eventArgs)

            try {
                [void][Orpheus.Native]::SendMessage($tokenBox.Handle, 0x1501, [System.IntPtr]1, 'Вставьте User Token')
            }
            catch {
            }

            [void]$tokenBox.Focus()
            Invoke-OrpheusStatusCheck
        })

    [void]$form.ShowDialog()
    $form.Dispose()

    return $ui.Result
}
