package cloud.yhlee.tube.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cloud.yhlee.tube.BuildConfig
import cloud.yhlee.tube.TubeApplication
import cloud.yhlee.tube.data.AppUpdater
import cloud.yhlee.tube.data.ReleaseUpdateInfo
import cloud.yhlee.tube.data.UpdateUiState
import cloud.yhlee.tube.player.PlaybackController
import cloud.yhlee.tube.ui.theme.EmeraldPrimary
import cloud.yhlee.tube.ui.theme.TextSecondary
import java.io.File

@Composable
fun SettingsScreen(
    onRequestOverlayPermission: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    onCheckUpdate: () -> Unit,
    onDownloadAndInstallUpdate: (ReleaseUpdateInfo) -> Unit,
    onInstallReadyApk: (File) -> Unit
) {
    val store = TubeApplication.instance.settingsStore
    val settings by store.settings.collectAsState()
    val updateState by AppUpdater.state.collectAsState()
    val hasOverlayPerm = PlaybackController.canDrawOverlays()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        SectionHeader("재생 설정")

        Text("기본 최대 화질", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(2160, 1440, 1080, 720, 480, 360).forEach { h ->
                FilterChip(
                    selected = settings.defaultMaxHeight == h,
                    onClick = { store.update { it.copy(defaultMaxHeight = h) } },
                    label = { Text("${h}p") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = EmeraldPrimary.copy(alpha = 0.22f),
                        selectedLabelColor = EmeraldPrimary
                    )
                )
            }
        }

        SettingSwitchRow(
            title = "백그라운드 재생 유지",
            subtitle = "화면을 끄거나 다른 앱으로 이동해도 오디오 계속 재생",
            checked = settings.backgroundPlayback,
            onCheckedChange = { v -> store.update { it.copy(backgroundPlayback = v) } }
        )

        SettingSwitchRow(
            title = "홈 이동 시 자동 PiP 전환",
            subtitle = "영상 재생 중 홈 버튼을 누르면 자동으로 작은 화면(PiP) 전환",
            checked = settings.autoPip,
            onCheckedChange = { v -> store.update { it.copy(autoPip = v) } }
        )

        SettingSwitchRow(
            title = "외국 영상 한국어 더빙 우선",
            subtitle = "끄면 영상 원본 음성을 기본 선택, 켜면 한국어 더빙 트랙이 있을 때 우선 재생",
            checked = settings.preferKoreanAudioDub,
            onCheckedChange = { v -> store.update { it.copy(preferKoreanAudioDub = v) } }
        )

        SettingSwitchRow(
            title = "기본 오디오 전용 모드",
            subtitle = "영상을 열 때 데이터 절약을 위해 오디오 스트림만 우선 재생",
            checked = settings.defaultAudioOnly,
            onCheckedChange = { v -> store.update { it.copy(defaultAudioOnly = v) } }
        )

        SettingSwitchRow(
            title = "다음 영상 자동 재생",
            subtitle = "현재 영상이 끝나면 대기열 또는 추천 영상으로 자동 이동",
            checked = settings.autoPlayNext,
            onCheckedChange = { v -> store.update { it.copy(autoPlayNext = v) } }
        )

        SettingSwitchRow(
            title = "마지막 재생 위치 이어보기",
            subtitle = "시청 기록에 저장된 위치부터 자동으로 이어서 재생",
            checked = settings.resumePlayback,
            onCheckedChange = { v -> store.update { it.copy(resumePlayback = v) } }
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

        SectionHeader("플로팅 팝업 권한")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("다른 앱 위에 표시 권한", fontWeight = FontWeight.Medium)
                Text(
                    text = if (hasOverlayPerm) "허용됨 · 자유 이동/크기 조절 팝업 사용 가능" else "미허용 · 플로팅 팝업 창을 쓰려면 권한이 필요합니다",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
            }
            OutlinedButton(onClick = onRequestOverlayPermission) {
                Text(if (hasOverlayPerm) "설정 열기" else "권한 허용")
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

        SectionHeader("SponsorBlock (영상 내 광고·인트로 자동 스킵)")

        SettingSwitchRow(
            title = "SponsorBlock 활성화",
            subtitle = "커뮤니티 DB 기반으로 유료광고/홍보/인트로 구간을 자동 건너뜀",
            checked = settings.sponsorBlockEnabled,
            onCheckedChange = { v -> store.update { it.copy(sponsorBlockEnabled = v) } }
        )

        if (settings.sponsorBlockEnabled) {
            SettingSwitchRow(
                title = "유료 광고 / 스폰서 (sponsor)",
                subtitle = "유튜버가 직접 소개하는 유료 광고 구간 스킵",
                checked = settings.sbSkipSponsor,
                onCheckedChange = { v -> store.update { it.copy(sbSkipSponsor = v) } }
            )
            SettingSwitchRow(
                title = "자체 홍보 (selfpromo)",
                subtitle = "굿즈·멤버십·타 채널 홍보 구간 스킵",
                checked = settings.sbSkipSelfPromo,
                onCheckedChange = { v -> store.update { it.copy(sbSkipSelfPromo = v) } }
            )
            SettingSwitchRow(
                title = "구독 / 좋아요 유도 (interaction)",
                subtitle = "'구독과 좋아요 알림 설정' 멘트 구간 스킵",
                checked = settings.sbSkipInteraction,
                onCheckedChange = { v -> store.update { it.copy(sbSkipInteraction = v) } }
            )
            SettingSwitchRow(
                title = "인트로 / 오프닝 (intro)",
                subtitle = "영상 초반 정적/로고 인트로 스킵",
                checked = settings.sbSkipIntro,
                onCheckedChange = { v -> store.update { it.copy(sbSkipIntro = v) } }
            )
            SettingSwitchRow(
                title = "아웃트로 / 엔딩 크레딧 (outro)",
                subtitle = "영상 마무리 카드·크레딧 스킵",
                checked = settings.sbSkipOutro,
                onCheckedChange = { v -> store.update { it.copy(sbSkipOutro = v) } }
            )
            SettingSwitchRow(
                title = "예고 / 요약 (preview)",
                subtitle = "하이라이트 미리보기·이전 요약 스킵",
                checked = settings.sbSkipPreview,
                onCheckedChange = { v -> store.update { it.copy(sbSkipPreview = v) } }
            )
            SettingSwitchRow(
                title = "뮤직비디오 비음악 구간 (music_offtopic)",
                subtitle = "뮤직비디오 내 대사·도입부 스킵",
                checked = settings.sbSkipMusicOffTopic,
                onCheckedChange = { v -> store.update { it.copy(sbSkipMusicOffTopic = v) } }
            )
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

        SectionHeader("로컬 데이터 백업 / 복원")
        Text(
            text = "구독 채널, 즐겨찾기, 로컬 재생목록을 JSON 파일로 내보내거나 복원합니다.",
            color = TextSecondary,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onExportBackup,
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                modifier = Modifier.weight(1f)
            ) { Text("JSON 백업 저장") }
            OutlinedButton(
                onClick = onImportBackup,
                modifier = Modifier.weight(1f)
            ) { Text("JSON 백업 복원") }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp))

        SectionHeader("앱 정보 및 자동 업데이트")
        Text("YhTube v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})", fontWeight = FontWeight.Medium)
        Text(
            text = "스트림 엔진: NewPipeExtractor ${BuildConfig.EXTRACTOR_VERSION} · Media3 ExoPlayer",
            color = TextSecondary,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(10.dp))

        when (val u = updateState) {
            is UpdateUiState.Checking -> {
                Text("최신 버전을 확인하는 중...", color = TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = EmeraldPrimary)
            }
            is UpdateUiState.UpToDate -> {
                Text("현재 최신 버전(v${u.currentVersion})을 사용 중입니다.", color = EmeraldPrimary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = onCheckUpdate, modifier = Modifier.fillMaxWidth()) {
                    Text("다시 확인")
                }
            }
            is UpdateUiState.Available -> {
                Text("새 버전 v${u.info.versionName} (code ${u.info.versionCode})이 있습니다.", color = EmeraldPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = { onDownloadAndInstallUpdate(u.info) },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("v${u.info.versionName} 다운로드 및 설치") }
            }
            is UpdateUiState.Downloading -> {
                Text("v${u.info.versionName} 다운로드 중... ${(u.progress * 100).toInt()}%", color = EmeraldPrimary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { u.progress }, modifier = Modifier.fillMaxWidth(), color = EmeraldPrimary)
            }
            is UpdateUiState.ReadyToInstall -> {
                Text("v${u.info.versionName} 다운로드 및 SHA-256 검증 완료", color = EmeraldPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = { onInstallReadyApk(u.apkFile) },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("지금 설치하기") }
            }
            is UpdateUiState.Error -> {
                Text(u.message, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = onCheckUpdate, modifier = Modifier.fillMaxWidth()) {
                    Text("업데이트 다시 확인")
                }
            }
            UpdateUiState.Idle -> {
                OutlinedButton(onClick = onCheckUpdate, modifier = Modifier.fillMaxWidth()) {
                    Text("최신 업데이트 확인")
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
        color = EmeraldPrimary,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
