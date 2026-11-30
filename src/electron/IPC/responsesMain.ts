import type { BrowserWindow, DesktopCapturerSource } from "electron"
import { app, desktopCapturer, screen, shell, systemPreferences } from "electron"
import fs from "fs"
import os from "os"
import path from "path"
import { uid } from "uid"
import { getMainWindow, isProd, mainWindow, maximizeMain, setGlobalMenu } from ".."
import type { MainResponses } from "../../types/IPC/Main"
import { Main } from "../../types/IPC/Main"
import type { ErrorLog, LyricSearchResult, OS } from "../../types/Main"
import { getAudioMetadata } from "../audio/audio"
import { openNowPlaying, setPlayingState, unsetPlayingAudio } from "../audio/nowPlaying"
import { canSync, getSyncTeams, hasDataChanged, hasTeamData, markAsNewSync, restoreCloudBackup, syncData } from "../cloud/syncManager"
import { ContentProviderRegistry } from "../contentProviders"
import { ChurchAppsChat } from "../contentProviders/churchApps/ChurchAppsChat"
import { deleteBackup, getBackups, restoreFiles } from "../data/backup"
import { getLocalIPs } from "../data/bonjour"
import { ensureNepaliBiblePresent, ensureNepaliBiblePresentSync, reseedHamroChurchData } from "../data/hamroMigration"
import { checkIfMediaDownloaded, downloadLessonsMedia, downloadMedia } from "../data/downloadMedia"
import { importShow } from "../data/import"
import { save } from "../data/save"
import { _store, appDataPath, config, createStores, getStore, getStoreValue, setStoreValue } from "../data/store"
import { captureSlide, doesMediaExist, getThumbnail, getThumbnailFolderPath, pdfToImage, saveImage } from "../data/thumbnails"
import { OutputHelper } from "../output/OutputHelper"
import { libreConvert } from "../output/ppt/libreConverter"
import { getPresentationApplications, presentationControl, startSlideshow } from "../output/ppt/presentation"
import { closeServers, startServers, updateServerData } from "../servers"
import { processAudioData, timecodeStart, timecodeStop, updateTimecodeValue } from "../timecode/timecode"
import { apiReturnData, broadcastMobileData, disconnectMobileClient, emitOSC, generateMobileRemoteToken, getConnectedMobileClients, getMobilePairingPin, startWebSocketAndRest, stopApiListener } from "../utils/api"
import { closeMain } from "../utils/close"
import { addToMediaFolder, bundleMediaFiles, createFolder, getDataFolderPath, getDataFolderRoot, getFileInfo, getMediaCodec, getMediaSyncFolderPath, getMediaTracks, getPaths, getSimularPaths, loadFile, loadShowsAsync, locateMediaFile, openInSystem, readExifData, readFile, readFolder, readFolderContent, selectFiles, selectFilesDialog, selectFolder, setMediaSyncFolderPath, writeFile } from "../utils/files"
import { getMachineId } from "../utils/helpers"
import { fetchNepaliTransliteration } from "../utils/nepaliTransliteration"
import { deleteAnalyticsServerData, getPrivacySettings, setAnalyticsConsent } from "../utils/softwareHeartbeat"
import { dismissSoftwarePromotion, getActiveSoftwarePromotions, openSoftwarePromotionLink, recordSoftwarePromotionImpression } from "../utils/softwarePromotions"
import { getStutiMediaFeed } from "../utils/stutiMedia"
import { LyricSearch } from "../utils/LyricSearch"
import { closeMidiInPorts, getMidiInputs, getMidiOutputs, receiveMidi, sendMidi } from "../utils/midi"
import { deleteShows, deleteShowsNotIndexed, getAllShows, getEmptyShows, refreshAllShows } from "../utils/shows"
import { correctSpelling } from "../utils/spellcheck"
import { executeSpotifyCommand, getSpotifyState } from "../utils/spotify"
import { checkForUpdates, downloadAndInstallUpdate } from "../updater"

export const mainResponses: MainResponses = {
    // DEV
    [Main.LOG]: (data) => console.info(data),
    [Main.IS_DEV]: () => !isProd,
    [Main.GET_CACHE_PATH]: () => getThumbnailFolderPath(),
    // APP
    [Main.VERSION]: () => getVersion(),
    [Main.GET_OS]: () => getOS(),
    [Main.DEVICE_ID]: () => getMachineId(),
    [Main.GET_DEVICE_NAME]: () => getDeviceName(),
    [Main.IP]: () => getLocalIPs(),
    [Main.CHECK_RAM_USAGE]: () => checkRamUsage(),
    // STORES
    [Main.SETTINGS]: () => getStore("SETTINGS"),
    [Main.SYNCED_SETTINGS]: () => getStore("SYNCED_SETTINGS"),
    [Main.STAGE]: () => getStore("STAGE"),
    [Main.PROJECTS]: () => getStore("PROJECTS"),
    [Main.OVERLAYS]: () => getStore("OVERLAYS"),
    [Main.TEMPLATES]: () => getStore("TEMPLATES"),
    [Main.EVENTS]: () => getStore("EVENTS"),
    [Main.MEDIA]: () => getStore("MEDIA"),
    [Main.THEMES]: () => getStore("THEMES"),
    [Main.DRIVE_API_KEY]: () => getStore("DRIVE_API_KEY"),
    [Main.HISTORY]: () => getStore("HISTORY"),
    [Main.USAGE]: () => getStore("USAGE"),
    [Main.CACHE]: () => getStore("CACHE"),
    // WINDOW
    [Main.CLOSE]: () => closeMain(),
    [Main.MAXIMIZE]: () => maximizeMain(),
    [Main.MAXIMIZED]: () => !!getMainWindow()?.isMaximized(),
    [Main.MINIMIZE]: () => getMainWindow()?.minimize(),
    [Main.FULLSCREEN]: () => getMainWindow()?.setFullScreen(!getMainWindow()?.isFullScreen()),
    [Main.SPELLCHECK]: (a) => correctSpelling(a),
    /// //////////////////////
    [Main.SAVE]: (a) => save(a),
    [Main.BACKUPS]: () => getBackups(),
    [Main.DELETE_BACKUP]: (data) => deleteBackup(data),
    [Main.IMPORT]: (data) => startImport(data),
    [Main.IMPORT_FILES]: (data) => importFiles(data),
    [Main.BIBLE]: (data) => loadScripture(data),
    [Main.SHOW]: (data) => loadShow(data),
    // MAIN
    [Main.SHOWS]: (() => loadShowsAsync()) as any,
    [Main.AUTO_UPDATE]: () => checkForUpdates({ manual: false }),
    [Main.CHECK_FOR_UPDATES]: (data) => checkForUpdates(data),
    [Main.DOWNLOAD_UPDATE]: (data) => downloadAndInstallUpdate(data),
    [Main.URL]: (data) => openURL(data),
    [Main.LANGUAGE]: (data) => setGlobalMenu(data.strings),
    [Main.GET_PATHS]: () => getPaths(),
    [Main.DATA_PATH]: () => getDataFolderRoot(),
    [Main.UPDATE_DATA_PATH]: (data) => {
        config.set("dataPath", data.newPath)
        createStores(data.oldPath)
    },
    [Main.LOG_ERROR]: (data) => logError(data),
    [Main.OPEN_LOG]: () => openInSystem(_store.ERROR_LOG?.path || ""),
    [Main.OPEN_CACHE]: () => openInSystem(getThumbnailFolderPath(), true),
    [Main.OPEN_APPDATA]: () => openInSystem(appDataPath, true),
    [Main.OPEN_FOLDER_PATH]: (folderPath) => safeOpenFolderPath(folderPath),
    [Main.OPEN_NOW_PLAYING]: () => openNowPlaying(),
    [Main.GET_STORE_VALUE]: (data) => getStoreValue(data),
    [Main.SET_STORE_VALUE]: (data) => setStoreValue(data),
    // SHOWS
    [Main.DELETE_SHOWS]: (data) => deleteShows(data),
    [Main.DELETE_SHOWS_NI]: (data) => deleteShowsNotIndexed(data),
    [Main.REFRESH_SHOWS]: () => refreshAllShows(),
    [Main.GET_EMPTY_SHOWS]: (data) => getEmptyShows(data),
    [Main.FULL_SHOWS_LIST]: () => getAllShows(),
    // OUTPUT
    [Main.GET_SCREENS]: () => getScreens(),
    [Main.GET_WINDOWS]: () => getScreens("window"),
    [Main.GET_DISPLAYS]: () => screen.getAllDisplays(),
    [Main.OUTPUT]: (_, e) => (e.sender.id === getMainWindow()?.webContents.id ? "false" : "true"),
    // MEDIA
    [Main.DOES_MEDIA_EXIST]: (data) => doesMediaExist(data),
    [Main.GET_THUMBNAIL]: async (data) => await getThumbnail(data),
    [Main.SAVE_IMAGE]: (data) => saveImage(data),
    [Main.PDF_TO_IMAGE]: (data) => pdfToImage(data),
    [Main.READ_EXIF]: (data) => readExifData(data),
    [Main.MEDIA_CODEC]: (data) => getMediaCodec(data),
    [Main.MEDIA_TRACKS]: (data) => getMediaTracks(data),
    [Main.DOWNLOAD_LESSONS_MEDIA]: (data) => downloadLessonsMedia(data),
    [Main.MEDIA_DOWNLOAD]: (data) => downloadMedia(data),
    [Main.MEDIA_IS_DOWNLOADED]: async (data) => await checkIfMediaDownloaded(data),
    [Main.NOW_PLAYING]: (data) => setPlayingState(data),
    [Main.NOW_PLAYING_UNSET]: () => unsetPlayingAudio(),
    // [Main.MEDIA_BASE64]: (data) => storeMedia(data),
    [Main.READ_AUDIO_METADATA]: async (data) => await getAudioMetadata(data.filePath),
    [Main.CAPTURE_SLIDE]: (data) => captureSlide(data),
    [Main.ACCESS_CAMERA_PERMISSION]: () => getPermission("camera"),
    [Main.ACCESS_MICROPHONE_PERMISSION]: () => getPermission("microphone"),
    [Main.ACCESS_SCREEN_PERMISSION]: () => getPermission("screen"),
    // PPT
    [Main.LIBREOFFICE_CONVERT]: (data) => libreConvert(data),
    [Main.SLIDESHOW_GET_APPS]: () => getPresentationApplications(),
    [Main.START_SLIDESHOW]: (data) => startSlideshow(data),
    [Main.PRESENTATION_CONTROL]: (data) => presentationControl(data),
    // SERVERS
    [Main.START]: (data) => startServers(data),
    [Main.STOP]: () => closeServers(),
    [Main.SERVER_DATA]: (data) => updateServerData(data),
    // WebSocket / REST / OSC / Mobile Remote
    [Main.WEBSOCKET_START]: (config) => startWebSocketAndRest(config),
    [Main.WEBSOCKET_STOP]: () => stopApiListener(),
    [Main.API_TRIGGER]: (data) => apiReturnData(data),
    [Main.EMIT_OSC]: (data) => emitOSC(data),
    [Main.MOBILE_CLIENTS_GET]: () => getConnectedMobileClients(),
    [Main.MOBILE_CLIENT_DISCONNECT]: (data) => disconnectMobileClient(data?.id || ""),
    [Main.MOBILE_BROADCAST]: (data) => broadcastMobileData(data),
    [Main.MOBILE_GENERATE_TOKEN]: () => generateMobileRemoteToken(),
    [Main.MOBILE_PAIRING_PIN_GET]: (data) => getMobilePairingPin(data?.token),
    // MIDI
    [Main.GET_MIDI_OUTPUTS]: () => getMidiOutputs(),
    [Main.GET_MIDI_INPUTS]: () => getMidiInputs(),
    [Main.SEND_MIDI]: (data) => {
        sendMidi(data)
    },
    [Main.RECEIVE_MIDI]: (data) => receiveMidi(data),
    [Main.CLOSE_MIDI]: (data) => closeMidiInPorts(data.id),
    // LYRICS
    [Main.GET_LYRICS]: (data) => getLyrics(data),
    [Main.SEARCH_LYRICS]: (data) => searchLyrics(data),
    // FILES
    [Main.RESTORE]: (data) => restoreFiles(data),
    [Main.RECORDER]: (data) => saveRecording(data),
    [Main.SYSTEM_OPEN]: (data) => safeSystemOpen(data),
    [Main.LOCATE_MEDIA_FILE]: (data) => locateMediaFile(data),
    [Main.GET_MEDIA_FOLDER_PATH]: () => getMediaSyncFolderPath(),
    [Main.SET_MEDIA_FOLDER_PATH]: (data) => setMediaSyncFolderPath(data),
    [Main.GET_SIMILAR]: (data) => getSimularPaths(data),
    [Main.BUNDLE_MEDIA_FILES]: (data) => bundleMediaFiles(data),
    [Main.MEDIA_FOLDER_COPY]: (data) => addToMediaFolder(data.paths),
    [Main.READ_BIBLES_FOLDER]: async () => {
        await ensureNepaliBiblePresent()
        return readBiblesFolder()
    },
    [Main.READ_HYMNS]: () => readHamroHymns(),
    [Main.SAVE_HYMN]: (data) => saveHamroHymn(data),
    [Main.DELETE_HYMN]: (data) => deleteHamroHymn(data),
    [Main.SYNC_HYMN_SHOWS]: (data) => syncHamroHymnShows(data),
    [Main.RESET_HYMNS]: () => resetHamroData(),
    [Main.NEPALI_TRANSLITERATE]: async (data) => await fetchNepaliTransliteration(data),
    [Main.FILE_INFO]: (data) => getFileInfo(data),
    [Main.READ_FOLDER]: (data) => readFolderContent(data),
    [Main.READ_FILE]: (data) => ({ content: readFile(data.path) }),
    [Main.OPEN_FOLDER]: (data) => selectFolder(data),
    [Main.OPEN_FILE]: (data) => selectFiles(data),
    // SYNC
    [Main.CAN_SYNC]: (data) => canSync(data),
    [Main.GET_TEAMS]: (data) => getSyncTeams(data),
    [Main.CLOUD_DATA]: (data) => hasTeamData(data),
    [Main.CLOUD_CHANGED]: (data) => hasDataChanged(data),
    [Main.CLOUD_SYNC]: (data) => syncData(data),
    [Main.RESTORE_CLOUD_BACKUP]: (data) => restoreCloudBackup(data),
    [Main.GET_CONVERSATION_ID]: (data) => getConversationId(data.teamId),
    [Main.SEND_SOCKET_MESSAGE]: (data) => sendSocketMessage(data),
    // Provider-based routing
    [Main.PROVIDER_LOAD_SERVICES]: async (data) => {
        if (data.cloudOnly) markAsNewSync()
        await ContentProviderRegistry.loadServices(data.providerId, data.cloudOnly || false, data.data)
    },
    [Main.PROVIDER_DISCONNECT]: (data) => {
        ContentProviderRegistry.disconnect(data.providerId, data.scope)
        return { success: true }
    },
    [Main.PROVIDER_STARTUP_LOAD]: async (data) => {
        await ContentProviderRegistry.startupLoad(data.providerId, data.scope || "", data.data, data.cloudOnly)
    },
    // Content Library
    [Main.GET_CONTENT_PROVIDERS]: () => {
        const providers = ContentProviderRegistry.getAvailableProviders()
        return providers.map((providerId) => {
            const provider = ContentProviderRegistry.getProvider(providerId)
            return {
                providerId,
                displayName: provider?.displayName || providerId,
                hasContentLibrary: provider?.hasContentLibrary || false
            }
        })
    },
    [Main.GET_CONTENT_LIBRARY]: async (data) => {
        const provider = ContentProviderRegistry.getProvider(data.providerId)
        if (!provider?.getContentLibrary) {
            console.error(`Provider ${data.providerId} does not support content library`)
            return []
        }
        return await provider.getContentLibrary()
    },
    [Main.GET_PROVIDER_CONTENT]: async (data) => {
        const provider = ContentProviderRegistry.getProvider(data.providerId)
        if (!provider?.getContent) {
            console.error(`Provider ${data.providerId} does not support getContent`)
            return []
        }
        return await provider.getContent(data.key)
    },
    [Main.CHECK_MEDIA_LICENSE]: async (data) => {
        const provider = ContentProviderRegistry.getProvider(data.providerId)
        if (!provider?.checkMediaLicense) {
            console.error(`Provider ${data.providerId} does not support checkMediaLicense`)
            return null
        }
        return await provider.checkMediaLicense(data.mediaId)
    },
    // Timecode
    [Main.TIMECODE_START]: (data) => timecodeStart(data),
    [Main.TIMECODE_STOP]: () => timecodeStop(),
    [Main.TIMECODE_VALUE]: (data) => updateTimecodeValue(data),
    [Main.TIMECODE_STATUS]: (data) => console.log(data),
    [Main.TIMECODE_AUDIO_DATA]: (data) => processAudioData(data),
    // Spotify
    [Main.SPOTIFY_GET_STATE]: () => getSpotifyState(),
    [Main.SPOTIFY_COMMAND]: async (data) => {
        await executeSpotifyCommand(data.command, data.value)
        return true
    },
    // Privacy & Anonymous Telemetry
    [Main.GET_PRIVACY_SETTINGS]: () => getPrivacySettings(),
    [Main.SET_ANALYTICS_CONSENT]: (data) => setAnalyticsConsent(!!data?.consent),
    [Main.DELETE_ANALYTICS_DATA]: () => deleteAnalyticsServerData(),
    // Software Promotions / Announcements
    [Main.GET_SOFTWARE_PROMOTION]: () => getActiveSoftwarePromotions(),
    [Main.DISMISS_SOFTWARE_PROMOTION]: (data) => dismissSoftwarePromotion(data),
    [Main.OPEN_SOFTWARE_PROMOTION]: (data) => openSoftwarePromotionLink(data),
    [Main.RECORD_SOFTWARE_PROMOTION_IMPRESSION]: (data) => recordSoftwarePromotionImpression(data),
    // Stuti Media YouTube Worship Catalog
    [Main.GET_STUTI_MEDIA_SONGS]: () => getStutiMediaFeed(false),
    [Main.REFRESH_STUTI_MEDIA_SONGS]: () => getStutiMediaFeed(true)
}

/// ///////

// IMPORT
export function startImport(data: { channel: string; format: { name: string; extensions: string[] }; settings?: any }) {
    const files: string[] = selectFilesDialog("", data.format)

    const needsFileAndNoFileSelected = data.format.extensions && !files.length
    if (needsFileAndNoFileSelected) return

    importShow(data.channel, files || null, data.settings || {})
}

function importFiles(data: { id: string; paths: string[] }) {
    importShow(data.id, data.paths, {})
}

const BLOCKED_EXECUTABLE_EXTENSIONS = new Set([
    ".exe",
    ".bat",
    ".cmd",
    ".com",
    ".msi",
    ".msp",
    ".ps1",
    ".psm1",
    ".psd1",
    ".vbs",
    ".vbe",
    ".js",
    ".jse",
    ".mjs",
    ".cjs",
    ".wsf",
    ".wsh",
    ".scr",
    ".hta",
    ".lnk",
    ".url",
    ".scf",
    ".pif",
    ".reg",
    ".jar",
    ".cpl",
    ".dll",
    ".inf",
    ".appref-ms",
    ".application",
    ".msc",
    ".sh",
    ".command"
])

function resolveSafePathInFolder(baseFolder: string, rawName: string, appendExtension = ""): string | null {
    if (typeof rawName !== "string") return null
    const trimmed = rawName.trim()
    if (!trimmed || trimmed.includes("\0")) return null

    const safeBase = path.basename(trimmed)
    if (!safeBase || safeBase === "." || safeBase === "..") return null

    const fileName = appendExtension ? safeBase + appendExtension : safeBase
    const resolvedFolder = path.resolve(baseFolder)
    const resolvedTarget = path.resolve(resolvedFolder, fileName)
    const folderPrefix = resolvedFolder.endsWith(path.sep) ? resolvedFolder : resolvedFolder + path.sep

    const isContained = process.platform === "win32" ? resolvedTarget.toLowerCase().startsWith(folderPrefix.toLowerCase()) : resolvedTarget.startsWith(folderPrefix)
    if (!isContained || resolvedTarget === resolvedFolder) return null

    return resolvedTarget
}

function hasNonDriveScheme(target: string): boolean {
    return !/^[a-zA-Z]:[\\/]/.test(target) && /^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(target)
}

function safeSystemOpen(target: string) {
    const raw = typeof target === "string" ? target.trim() : ""
    if (!raw || raw.includes("\0")) return

    if (/^(https?:|mailto:)/i.test(raw)) {
        try {
            const parsed = new URL(raw)
            if (parsed.protocol === "http:" || parsed.protocol === "https:" || parsed.protocol === "mailto:") {
                void shell.openExternal(parsed.toString())
            }
        } catch {
            console.warn("Blocked invalid external URL in SYSTEM_OPEN")
        }
        return
    }

    if (hasNonDriveScheme(raw)) {
        console.warn("Blocked unsafe URI scheme in SYSTEM_OPEN")
        return
    }

    // Strip trailing dots/spaces and block NTFS alternate data stream suffixes
    const withoutAds = process.platform === "win32" && /^[a-zA-Z]:/.test(raw) ? raw.slice(0, 2) + raw.slice(2).split(":")[0] : raw.split(":")[0]
    const normalizedForExt = (process.platform === "win32" ? withoutAds : raw).replace(/[.\s]+$/, "")
    const ext = path.extname(normalizedForExt).toLowerCase()
    if (BLOCKED_EXECUTABLE_EXTENSIONS.has(ext)) {
        console.warn(`Blocked executable/script extension in SYSTEM_OPEN: ${ext}`)
        return
    }

    openInSystem(path.resolve(raw), false)
}

function safeOpenFolderPath(folderPath: string) {
    const raw = typeof folderPath === "string" ? folderPath.trim() : ""
    if (!raw || raw.includes("\0") || hasNonDriveScheme(raw)) return

    const resolved = path.resolve(raw)
    try {
        const stat = fs.statSync(resolved)
        if (stat.isDirectory()) {
            void shell.openPath(resolved).catch((err) => console.error("Could not open system folder: " + String(err)))
        } else {
            shell.showItemInFolder(resolved)
        }
    } catch {
        openInSystem(resolved, false)
    }
}

// BIBLE
export function loadScripture(msg: { id: string; name: string }) {
    if (msg?.name === "Nepali Bible") {
        ensureNepaliBiblePresentSync()
    }

    const rawName = String(msg?.name || "")
    const bibleFolder: string = getDataFolderPath("scriptures")
    const filePath = resolveSafePathInFolder(bibleFolder, rawName, ".fsb")
    if (!filePath) return { error: "not_found", id: msg?.id || "" }

    let bible = loadFile(filePath, msg.id)

    // pre v0.5.6
    if (bible.error) {
        const legacyFolder = path.join(app.getPath("documents"), "Bibles")
        const legacyPath = resolveSafePathInFolder(legacyFolder, rawName, ".fsb")
        if (legacyPath) bible = loadFile(legacyPath, msg.id)
    }

    // convert "value" keys to correct "text" key, pre v1.3.0
    if (bible.content?.[1]?.books?.[0]?.chapters?.[0]?.verses?.[0]?.value) {
        bible.content[1].books.forEach((book: any) => {
            book.chapters.forEach((chapter: any) => {
                chapter.verses.forEach((verse: any) => {
                    if (!verse.text) {
                        verse.text = verse.value || ""
                        delete verse.value
                    }
                })
            })
        })
    }

    return bible
}

function readBiblesFolder() {
    const bibleFolder: string = getDataFolderPath("scriptures")
    const names = readFolder(bibleFolder)
    return names.map((name) => {
        const filePath = path.join(bibleFolder, name)
        return { path: filePath, name: name.replace(/\.fsb$/i, "") }
    })
}

const RETRYABLE_FS_ERRORS = new Set(["EBUSY", "EPERM", "EACCES", "EMFILE", "ENFILE"])
let hymnWriteQueue: Promise<any> = Promise.resolve()

function enqueueHymnWrite<T>(task: () => Promise<T>): Promise<T> {
    const next = hymnWriteQueue.then(task, task)
    hymnWriteQueue = next.catch(() => {})
    return next
}

async function delayMs(ms: number) {
    await new Promise((resolve) => setTimeout(resolve, ms))
}

async function readTextFileSafeAsync(filePath: string): Promise<string> {
    try {
        return await fs.promises.readFile(filePath, "utf8")
    } catch (error: any) {
        if (error?.code === "ENOENT") return ""
        throw error
    }
}

async function writeTextFileSafeAsync(filePath: string, content: string): Promise<void> {
    const dir = path.dirname(filePath)
    const base = path.basename(filePath)
    const tempPath = path.join(dir, `.${base}.${Date.now()}-${uid(6)}.tmp`)

    try {
        await fs.promises.writeFile(tempPath, content, "utf8")

        let lastErr: any = null
        for (let attempt = 0; attempt < 5; attempt++) {
            try {
                await fs.promises.rename(tempPath, filePath)
                return
            } catch (err: any) {
                lastErr = err
                if (!RETRYABLE_FS_ERRORS.has(String(err?.code || ""))) break
                await delayMs(60 * (attempt + 1))
            }
        }

        // Fallback for OneDrive/Windows transient rename locks: write directly with retry
        await fs.promises.unlink(tempPath).catch(() => {})
        for (let attempt = 0; attempt < 5; attempt++) {
            try {
                await fs.promises.writeFile(filePath, content, "utf8")
                return
            } catch (err: any) {
                lastErr = err
                if (!RETRYABLE_FS_ERRORS.has(String(err?.code || ""))) break
                await delayMs(60 * (attempt + 1))
            }
        }

        throw lastErr || new Error(`Failed to write file: ${filePath}`)
    } catch (err) {
        await fs.promises.unlink(tempPath).catch(() => {})
        throw err
    }
}

async function findLinkedHymnShowFilesAsync(showsFolder: string, hymnId: string): Promise<string[]> {
    const lowerId = hymnId.toLowerCase()
    const suffix = `-${lowerId}.show`
    const candidates = new Set<string>()

    try {
        const allShows = (_store.SHOWS?.store || {}) as Record<string, any>
        for (const [showId, entry] of Object.entries(allShows)) {
            if (!entry || typeof entry !== "object") continue
            const metaKey = String(entry?.quickAccess?.metadata?.hymnSourceKey || "")
            const name = String(entry?.name || showId)
            const isLegacy = entry?.origin === "hamro-hymns" && !metaKey && name.toLowerCase().endsWith(`-${lowerId}`)
            if (metaKey === hymnId || isLegacy) {
                candidates.add(path.join(showsFolder, `${name}.show`))
            }
        }
    } catch {
        // Ignore store access errors and rely on filename suffix scan below
    }

    try {
        const fileNames = await fs.promises.readdir(showsFolder)
        for (const fileName of fileNames) {
            if (fileName.toLowerCase().endsWith(suffix)) {
                candidates.add(path.join(showsFolder, fileName))
            }
        }
    } catch {
        // Ignore missing shows folder
    }

    return Array.from(candidates)
}

async function readHamroHymns() {
    const excludedSourceKeys = new Set(["song1928", "song1929", "song1930"])

    const normalizePayload = async (content: string, filePath: string) => {
        try {
            const payload = JSON.parse(content)
            if (!Array.isArray(payload?.categories)) return content

            let changed = false
            if (payload.version !== 2) {
                payload.version = 2
                changed = true
            }
            if (payload.language !== "ne") {
                payload.language = "ne"
                changed = true
            }
            if (payload.source?.name !== "Aradhana Studio" || payload.source?.url !== "https://hamrocms.com") {
                payload.source = { name: "Aradhana Studio", url: "https://hamrocms.com" }
                changed = true
            }

            payload.categories = payload.categories.map((category: any) => {
                if (!Array.isArray(category?.songs)) return category
                const songs = category.songs.filter((song: any) => !excludedSourceKeys.has(String(song?.sourceKey || "")))
                if (songs.length !== category.songs.length) changed = true
                return { ...category, songs }
            })

            if (!changed) return content
            const nextContent = JSON.stringify(payload, null, 2)
            await writeTextFileSafeAsync(filePath, nextContent).catch(() => {})
            return nextContent
        } catch {
            return content
        }
    }

    const root = getDataFolderRoot()
    const primaryPath = path.join(root, "data", "nepali_hymns.json")
    const primaryContent = await readTextFileSafeAsync(primaryPath)
    if (primaryContent)
        return {
            path: primaryPath,
            content: await normalizePayload(primaryContent, primaryPath)
        }

    const candidates = [path.join(root, "nepali_hymns.json"), path.join(root, "imports", "nepali_hymns.json"), path.join(root, "imports", "Hymns", "nepali_hymns.json"), path.join(root, "imports", "Aradhana Studio", "nepali_hymns.json"), path.join(root, "imports", "Hamro Church", "nepali_hymns.json"), path.join(root, "import", "nepali_hymns.json"), path.join("C:\\Mandali Show", "church-presentation-app", "data", "nepali_hymns.json")]

    for (const candidate of candidates) {
        const content = await readTextFileSafeAsync(candidate)
        if (content) return { path: candidate, content: await normalizePayload(content, candidate) }
    }

    return { path: null, content: null }
}

function applyHymnRecordToPayload(
    payload: any,
    data: { id?: string; title: string; titleEn?: string; lyrics: string; categoryId: "bhajan" | "chorus" | "children" | "new"; number?: string; authors?: string }
) {
    if (!Array.isArray(payload.categories)) payload.categories = []
    payload.version = 2
    payload.language = "ne"
    payload.source = { name: "Aradhana Studio", url: "https://hamrocms.com" }

    const categoryNameMap = {
        bhajan: "Bhajan",
        chorus: "Chorus",
        children: "Bal Sangati",
        new: "New Songs"
    } as const

    const categoryName = categoryNameMap[data.categoryId] || "Bhajan"
    let category = payload.categories.find((entry: any) => String(entry.name || "").toLowerCase() === categoryName.toLowerCase())
    if (!category) {
        category = { name: categoryName, songs: [] }
        payload.categories.push(category)
    }
    if (!Array.isArray(category.songs)) category.songs = []

    const editId = String(data.id || "").trim()
    const hymnId = editId || `manual-${Date.now()}`
    const normalizedLyrics = String(data.lyrics || "")
        .replace(/\r\n/g, "\n")
        .trim()
    const slides = normalizedLyrics
        .split(/\n\s*\n/)
        .map((entry) => entry.trim())
        .filter(Boolean)

    const toAsciiDigits = (raw: string) => raw.replace(/[०-९]/g, (d) => String(d.charCodeAt(0) - 0x0966))
    const trimmedNumber = toAsciiDigits(String(data.number || "")).replace(/[^\d]/g, "")
    const manualPrefix = data.categoryId === "chorus" ? "c" : data.categoryId === "children" ? "ch" : data.categoryId === "new" ? "n" : "s"

    // When editing, keep the original song book references (kb:, mg:, sz:...) and source page, so the hymn book number is not lost.
    // kb refs of another category are dropped, so an explicit category change by the user is respected.
    // If the user explicitly clears the number while editing, drop kb: refs too so the cleared state persists.
    let previousSong: any = null
    if (editId) {
        for (const entry of payload.categories) {
            const found = Array.isArray(entry.songs) ? entry.songs.find((song: any) => String(song.sourceKey || "") === editId) : null
            if (found) {
                previousSong = found
                break
            }
        }
    }
    const kbPatterns = {
        bhajan: /^(?:[a-z]+)?s\d+$/i,
        chorus: /^(?:[a-z]+)?c\d+$/i,
        children: /^(?:[a-z]+)?ch\d+$/i,
        new: /^(?:[a-z]+)?(?:nw|np|ms)\d+$/i
    } as const
    const keptRefs: string[] = (Array.isArray(previousSong?.sourceRefs) ? previousSong.sourceRefs : []).filter((ref: any) => {
        const [prefix = "", code = ""] = String(ref || "").split(":")
        if (prefix.toLowerCase() === "manual") return false
        if (prefix.toLowerCase() === "kb") {
            if (editId && !trimmedNumber) return false
            return (kbPatterns[data.categoryId] || kbPatterns.bhajan).test(toAsciiDigits(code.trim()))
        }
        return true
    })
    const sourceRefs = trimmedNumber ? [`manual:${manualPrefix}${trimmedNumber}`, ...keptRefs] : keptRefs
    const now = Date.now()
    const songRecord = {
        sourceKey: hymnId,
        sourcePage: String(previousSong?.sourcePage || ""),
        title: String(data.title || "").trim(),
        titleEn: String(data.titleEn || "").trim() || null,
        category: categoryName,
        language: "ne",
        sourceRefs,
        lyrics: normalizedLyrics,
        slides,
        authors: String(data.authors || "").trim(),
        hasLyrics: true,
        updatedAt: now,
        rawDetails: editId ? (trimmedNumber ? `Edited (${trimmedNumber})` : "Edited manually") : trimmedNumber ? `Added manually (${trimmedNumber})` : "Added manually"
    }

    // When editing, drop the previous copy from every category before re-adding it.
    if (editId) {
        for (const entry of payload.categories) {
            if (Array.isArray(entry.songs)) entry.songs = entry.songs.filter((song: any) => String(song.sourceKey || "") !== editId)
        }
    }

    category.songs.push(songRecord)
    return { editId, hymnId, songRecord, trimmedNumber, now }
}

function saveHamroHymn(data: { id?: string; title: string; titleEn?: string; lyrics: string; categoryId: "bhajan" | "chorus" | "children" | "new"; number?: string; authors?: string }) {
    return enqueueHymnWrite(async () => {
        try {
            const dataFolder = createFolder(path.join(getDataFolderRoot(), "data"))
            const targetPath = path.join(dataFolder, "nepali_hymns.json")

            let payload: any = null
            const existingContent = await readTextFileSafeAsync(targetPath)
            if (existingContent) {
                payload = JSON.parse(existingContent)
            } else {
                const fallback = await readHamroHymns()
                payload = fallback.content
                    ? JSON.parse(fallback.content)
                    : {
                          version: 2,
                          source: { name: "Aradhana Studio" },
                          language: "ne",
                          categories: []
                      }
            }

            const { editId, hymnId, songRecord, trimmedNumber, now } = applyHymnRecordToPayload(payload, data)

            await writeTextFileSafeAsync(targetPath, JSON.stringify(payload, null, 2))

            // Only edits can have existing linked .show files on disk; sync only indexed/matching files asynchronously.
            if (editId) {
                await syncHymnShowFilesOnDiskAsync(hymnId, songRecord, data.categoryId, trimmedNumber, now)
            }

            return { success: true, path: targetPath, id: hymnId }
        } catch (error) {
            return {
                success: false,
                error: error instanceof Error ? error.message : String(error)
            }
        }
    })
}

function deleteHamroHymn(data: { id: string }) {
    return enqueueHymnWrite(async () => {
        try {
            const hymnId = String(data?.id || "").trim()
            if (!hymnId) {
                return { success: false, error: "Missing hymn ID." }
            }
            if (/^(?:song\d+|stuti-[A-Za-z0-9_-]{11})$/i.test(hymnId)) {
                return { success: false, error: "Built-in system hymns cannot be deleted." }
            }

            const dataFolder = createFolder(path.join(getDataFolderRoot(), "data"))
            const targetPath = path.join(dataFolder, "nepali_hymns.json")

            const existingContent = (await readTextFileSafeAsync(targetPath)) || (await readHamroHymns()).content
            if (!existingContent) {
                return { success: false, error: "Hymn catalog not found." }
            }

            const payload = JSON.parse(existingContent)
            if (!Array.isArray(payload?.categories)) {
                return { success: false, error: "Invalid hymn catalog." }
            }

            let removedCount = 0
            for (const category of payload.categories) {
                if (!Array.isArray(category?.songs)) continue
                const before = category.songs.length
                category.songs = category.songs.filter((song: any) => String(song?.sourceKey || "") !== hymnId)
                removedCount += before - category.songs.length
            }

            if (removedCount === 0) {
                return { success: false, error: "Hymn not found." }
            }

            await writeTextFileSafeAsync(targetPath, JSON.stringify(payload, null, 2))

            // Remove only indexed/matching linked .show files on disk asynchronously
            const deletedShowIds: string[] = []
            try {
                const showsFolder = getDataFolderPath("shows")
                const candidatePaths = await findLinkedHymnShowFilesAsync(showsFolder, hymnId)
                for (const fullPath of candidatePaths) {
                    const raw = await readTextFileSafeAsync(fullPath)
                    if (!raw || !raw.includes(hymnId)) continue
                    try {
                        const parsed = JSON.parse(raw)
                        const showId = Array.isArray(parsed) ? String(parsed[0] || "") : ""
                        const show = Array.isArray(parsed) ? parsed[1] : parsed
                        const metaKey = String(show?.quickAccess?.metadata?.hymnSourceKey || "")
                        const isLegacy = show?.origin === "hamro-hymns" && !metaKey && path.basename(fullPath).toLowerCase().endsWith(`-${hymnId.toLowerCase()}.show`)
                        if (metaKey === hymnId || isLegacy) {
                            if (showId) deletedShowIds.push(showId)
                            await fs.promises.unlink(fullPath).catch(() => {})
                        }
                    } catch {
                        // Ignore malformed show files
                    }
                }
            } catch (err) {
                console.warn("Could not clean up custom hymn show files on disk:", err)
            }

            return { success: true, deletedShowIds }
        } catch (error) {
            return {
                success: false,
                error: error instanceof Error ? error.message : String(error)
            }
        }
    })
}

function inferHymnSlideGroup(text: string): "chorus" | "verse" {
    const trimmed = String(text || "").trim().toLowerCase()
    if (trimmed.startsWith("को.") || trimmed.includes("कोरस") || trimmed.includes("chorus")) return "chorus"
    return "verse"
}

async function syncHymnShowFilesOnDiskAsync(
    hymnId: string,
    songRecord: { title: string; titleEn: string | null; slides: string[]; authors: string; rawDetails: string },
    categoryId: "bhajan" | "chorus" | "children" | "new",
    cleanNumber: string,
    syncedAt: number
) {
    if (!hymnId || !songRecord.slides.length) return
    try {
        const showsFolder = getDataFolderPath("shows")
        const candidatePaths = await findLinkedHymnShowFilesAsync(showsFolder, hymnId)
        for (const fullPath of candidatePaths) {
            const raw = await readTextFileSafeAsync(fullPath)
            if (!raw) continue

            let parsed: any
            try {
                parsed = JSON.parse(raw)
            } catch {
                continue
            }
            const showId = Array.isArray(parsed) ? parsed[0] : null
            const show = Array.isArray(parsed) ? parsed[1] : parsed
            if (!show || typeof show !== "object") continue

            const fileName = path.basename(fullPath)
            const metaSourceKey = String(show?.quickAccess?.metadata?.hymnSourceKey || "")
            const isLegacyMigrated = show?.origin === "hamro-hymns" && !metaSourceKey && fileName.toLowerCase().endsWith(`-${hymnId.toLowerCase()}.show`)
            if (metaSourceKey !== hymnId && !isLegacyMigrated) continue

            const existingLayoutIds = Object.keys(show.layouts || {})
            const activeLayoutId = (show.settings?.activeLayout && show.layouts?.[show.settings.activeLayout] ? show.settings.activeLayout : existingLayoutIds[0]) || uid()
            const existingLayout = show.layouts?.[activeLayoutId] || { name: "मूल", notes: "", slides: [] }

            const nextSlides: Record<string, any> = {}
            const nextLayoutSlides: { id: string }[] = []
            for (const slideText of songRecord.slides) {
                const slideId = uid()
                const grp = inferHymnSlideGroup(slideText)
                nextSlides[slideId] = {
                    group: grp,
                    globalGroup: grp,
                    color: null,
                    settings: {},
                    notes: "",
                    items: [
                        {
                            type: "text",
                            style: "top:88px;left:50px;height:904px;width:1820px;font-family:NotoSansDevanagari;",
                            lines: slideText.split("\n").map((line: string) => ({ align: "", text: [{ value: line, style: "font-size: 100px;" }] }))
                        }
                    ]
                }
                nextLayoutSlides.push({ id: slideId })
            }

            const nextQuickAccess: Record<string, any> = {
                ...(show.quickAccess || {}),
                metadata: {
                    ...(show.quickAccess?.metadata || {}),
                    hymnSourceKey: hymnId,
                    hymnCategoryId: categoryId,
                    hymnTitleEn: songRecord.titleEn || "",
                    hymnSyncedAt: syncedAt
                }
            }
            if (cleanNumber) nextQuickAccess.number = cleanNumber
            else delete nextQuickAccess.number

            const updatedShow = {
                ...show,
                origin: "hamro-hymns",
                quickAccess: nextQuickAccess,
                meta: {
                    ...(show.meta || {}),
                    title: songRecord.title,
                    number: cleanNumber || undefined,
                    author: songRecord.authors || undefined,
                    copyright: songRecord.rawDetails || undefined
                },
                timestamps: {
                    ...(show.timestamps || { created: syncedAt, used: null }),
                    modified: syncedAt
                },
                slides: nextSlides,
                layouts: {
                    ...(show.layouts || {}),
                    [activeLayoutId]: {
                        ...existingLayout,
                        slides: nextLayoutSlides
                    }
                }
            }

            const serialized = showId ? JSON.stringify([showId, updatedShow]) : JSON.stringify(updatedShow)
            await writeTextFileSafeAsync(fullPath, serialized)
        }
    } catch (err) {
        console.warn("Could not sync linked hymn show files on disk:", err)
    }
}

export function syncHamroHymnShows(
    updates: {
        id?: string
        title: string
        titleEn?: string
        lyrics: string
        categoryId: "bhajan" | "chorus" | "children" | "new"
        number?: string
        authors?: string
        modifiedAt?: number
    }[] = []
) {
    return enqueueHymnWrite(async () => {
        const normalize = (value: any) =>
            String(value || "")
                .replace(/\r\n/g, "\n")
                .replace(/\r/g, "\n")
                .trim()
        const normalizeCategory = (value: any) => {
            const category = String(value || "")
                .trim()
                .toLowerCase()
            if (category === "chorus") return "chorus"
            if (category === "children") return "children"
            if (category === "new") return "new"
            return "bhajan"
        }
        const toAsciiDigits = (raw: string) => raw.replace(/[०-९]/g, (d) => String(d.charCodeAt(0) - 0x0966))
        const normalizeNumber = (value: any) => toAsciiDigits(String(value || "")).replace(/[^\d]/g, "")
        const extractNumber = (sourceRefs: any[] = []) => {
            for (const ref of sourceRefs) {
                const match = toAsciiDigits(String(ref || "")).match(/:(?:[a-z]+)?(\d+)\s*$/i)
                if (match?.[1]) return String(Number.parseInt(match[1], 10))
            }
            return ""
        }
        const getSongLyrics = (song: any) => {
            const lyrics = normalize(song?.lyrics)
            if (lyrics) return lyrics
            if (Array.isArray(song?.slides))
                return song.slides
                    .map((slide: any) => normalize(slide))
                    .filter(Boolean)
                    .join("\n\n")
            return ""
        }
        const findExistingSong = (payload: any, data: { id?: string; title: string; number?: string }) => {
            const editId = normalize(data.id)
            const title = normalize(data.title)
            const number = normalizeNumber(data.number)
            const matches: {
                song: any
                categoryId: "bhajan" | "chorus" | "children" | "new"
            }[] = []

            for (const category of payload?.categories || []) {
                const categoryId = normalizeCategory(category?.name)
                for (const song of category?.songs || []) {
                    if (editId && String(song?.sourceKey || "") === editId) return { song, categoryId }
                    if (!title || normalize(song?.title) !== title) continue
                    const songNumber = normalize(extractNumber(song?.sourceRefs || []))
                    if (!number || songNumber === number) matches.push({ song, categoryId })
                }
            }

            return matches.length === 1 ? matches[0] : null
        }

        try {
            const dataFolder = createFolder(path.join(getDataFolderRoot(), "data"))
            const targetPath = path.join(dataFolder, "nepali_hymns.json")
            const existingContent = (await readTextFileSafeAsync(targetPath)) || (await readHamroHymns()).content
            const payload = existingContent ? JSON.parse(existingContent) : { categories: [] }
            let updated = 0
            const syncedRecords: { hymnId: string; songRecord: any; categoryId: "bhajan" | "chorus" | "children" | "new"; trimmedNumber: string; now: number }[] = []

            for (const update of updates || []) {
                const title = normalize(update?.title)
                const lyrics = normalize(update?.lyrics)
                if (!title || !lyrics) continue

                const matched = findExistingSong(payload, update)
                const currentSong = matched?.song
                const nextCategoryId = normalizeCategory(update?.categoryId)

                if (currentSong) {
                    const songUpdatedAt = Number(currentSong?.updatedAt || 0)
                    const showModifiedAt = Number(update?.modifiedAt || 0)
                    // Never let an older cached .show overwrite a newer Edit Hymn update
                    if (songUpdatedAt > 0 && showModifiedAt <= songUpdatedAt) continue
                    if (showModifiedAt <= 0) continue

                    const unchanged = normalize(currentSong?.title) === title && normalize(currentSong?.titleEn) === normalize(update?.titleEn) && normalize(currentSong?.authors) === normalize(update?.authors) && normalizeNumber(extractNumber(currentSong?.sourceRefs || [])) === normalizeNumber(update?.number) && matched?.categoryId === nextCategoryId && getSongLyrics(currentSong) === lyrics

                    if (unchanged) continue
                } else {
                    // Never re-create a deleted hymn from a leftover .show entry
                    continue
                }

                const applied = applyHymnRecordToPayload(payload, {
                    id: matched?.song?.sourceKey || update.id,
                    title,
                    titleEn: normalize(update?.titleEn) || undefined,
                    lyrics,
                    categoryId: nextCategoryId,
                    number: normalizeNumber(update?.number) || undefined,
                    authors: normalize(update?.authors) || undefined
                })
                syncedRecords.push({ ...applied, categoryId: nextCategoryId })
                updated += 1
            }

            if (updated > 0) {
                await writeTextFileSafeAsync(targetPath, JSON.stringify(payload, null, 2))
                for (const rec of syncedRecords) {
                    await syncHymnShowFilesOnDiskAsync(rec.hymnId, rec.songRecord, rec.categoryId, rec.trimmedNumber, rec.now)
                }
            }

            return { success: true, updated }
        } catch (error) {
            return {
                success: false,
                error: error instanceof Error ? error.message : String(error)
            }
        }
    })
}

async function resetHamroData() {
    try {
        await reseedHamroChurchData()
        return { success: true }
    } catch (error) {
        return {
            success: false,
            error: error instanceof Error ? error.message : String(error)
        }
    }
}

// SHOW
export function loadShow(msg: { id: string; name: string }) {
    const showsFolder = getDataFolderPath("shows")
    const rawName = String(msg?.name || msg?.id || "")
    const filePath = resolveSafePathInFolder(showsFolder, rawName, ".show")
    if (!filePath) return { error: "not_found", id: msg?.id || "" }

    const show = loadFile(filePath, msg.id)

    return show
}

function getVersion() {
    try {
        return app.getVersion()
    } catch (err) {
        console.error("Could not get version:", err)
        return "0.0.0"
    }
}

async function getConversationId(teamId: string): Promise<string | null> {
    return ChurchAppsChat.getOrCreateConversation(teamId)
}

async function sendSocketMessage(data: { churchId: string; teamId: string; displayName: string; content: string }): Promise<boolean> {
    const conversationId = await ChurchAppsChat.getOrCreateConversation(data.teamId)
    if (!conversationId) return false
    return ChurchAppsChat.sendMessage({
        churchId: data.churchId,
        conversationId,
        displayName: data.displayName,
        content: data.content
    })
}

function getOS() {
    return { platform: os.platform(), name: "", arch: os.arch() } as OS
}

function getDeviceName() {
    return "HamroChurch"
}

function checkRamUsage() {
    const total = os.totalmem()
    const free = os.freemem()

    return { total, free, performanceMode: shouldEnablePerformanceMode() }

    function shouldEnablePerformanceMode() {
        const totalGB = total / 1024 / 1024 / 1024
        const lowTotalRAM = totalGB <= 8

        const usedPercent = (total - free) / total
        const highUsage = usedPercent > 0.98

        return lowTotalRAM || highUsage
    }
}

// URL: open url in default web browser (strictly restricted to http/https schemes)
export const openURL = (url: string) => {
    const raw = String(url || "").trim()
    if (!raw) return

    try {
        const parsed = new URL(raw)
        if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
            console.warn(`Blocked unsafe external URL scheme: ${parsed.protocol}`)
            return
        }
        void shell.openExternal(parsed.toString())
    } catch {
        console.warn("Blocked invalid external URL")
    }
}

async function searchLyrics({ artist, title }: { artist: string; title: string }) {
    const songs = await LyricSearch.search(artist, title)
    return songs
}

async function getLyrics({ song }: { song: LyricSearchResult }) {
    const lyrics = await LyricSearch.get(song)
    return {
        lyrics,
        source: song.source,
        title: song.title,
        artist: song.artist
    }
}

// GET DEVICE MEDIA PERMISSION
function getPermission(id: "camera" | "microphone" | "screen") {
    if (process.platform !== "darwin") return

    if (id === "screen") systemPreferences.getMediaAccessStatus(id)
    else systemPreferences.askForMediaAccess(id)
}

function getScreens(type: "window" | "screen" = "screen"): Promise<{ name: string; id: string }[]> {
    return new Promise((resolve) => {
        desktopCapturer
            .getSources({ types: [type] })
            .then((sources) => {
                let screens: { name: string; id: string }[] = []
                sources.map((source) => screens.push({ name: source.name, id: source.id }))
                if (type === "window") screens = addFreeShowWindows(screens, sources)

                resolve(screens)
            })
            .catch((err) => {
                console.error("Could not get screens:", err)
                resolve([])
            })
    })

    function addFreeShowWindows(screens: { name: string; id: string }[], sources: DesktopCapturerSource[]) {
        const windows: BrowserWindow[] = []
        OutputHelper.getAllOutputs().forEach((output) => {
            if (output.window) windows.push(output.window)
        })
        ;[mainWindow!, ...windows].forEach((window) => {
            const mediaId = window?.getMediaSourceId()
            const windowsAlreadyExists = sources.find((a) => a.id === mediaId)
            if (windowsAlreadyExists) return

            screens.push({ name: window?.getTitle(), id: mediaId })
        })

        return screens
    }
}

// RECORDER
// only open once per session
let systemOpened = false
export function saveRecording(data: { blob: ArrayBuffer; name: string }) {
    const folder = getDataFolderPath("recordings")
    const filePath = resolveSafePathInFolder(folder, String(data?.name || ""))
    if (!filePath) {
        console.warn("Blocked invalid recording filename")
        return
    }

    const ext = path.extname(filePath).toLowerCase()
    if (BLOCKED_EXECUTABLE_EXTENSIONS.has(ext)) {
        console.warn(`Blocked unsafe recording extension: ${ext}`)
        return
    }

    const buffer = Buffer.from(data.blob)
    writeFile(filePath, buffer)

    if (!systemOpened) {
        openInSystem(folder, true)
        systemOpened = true
    }
}

// ERROR LOGGER
const maxLogLength = 250
export function logError(log: ErrorLog, key: "main" | "renderer" | "request" = "renderer") {
    if (!isProd) log.dev = true

    const storedLog = getStore("ERROR_LOG")

    let previousLog = storedLog[key] || []
    previousLog.push(log)

    if (previousLog.length > maxLogLength) previousLog = previousLog.slice(previousLog.length - maxLogLength)
    if (!previousLog.length) return

    // _store.ERROR_LOG?.clear()
    _store.ERROR_LOG?.set({ [key]: previousLog })
}

const ERROR_FILTER = [
    "ENOENT: no such file or directory", // file/folder does not exist
    "::internal::", // internal errors (v8 / partition_alloc)
    "crash_reporter::DumpWithoutCrashing", // chromium crashes
    "ERR_INTERNET_DISCONNECTED", // internet disconnected
    "First argument to DataView constructor must be an ArrayBuffer" // mp4box issue
]
export function catchErrors() {
    process.on("uncaughtException", (err) => {
        if (ERROR_FILTER.find((a) => err.message.includes(a))) return
        logError(createLog(err), "main")
    })
}

export function createLog(err: Error) {
    return {
        time: new Date(),
        os: process.platform || "Unknown",
        version: getVersion(),
        type: "Uncaught Exception",
        source: "See stack",
        message: err.message,
        stack: err.stack
    } as ErrorLog
}

export function autoErrorReport() {
    // Third-party Sentry error telemetry disabled for Zero-PII compliance.
}

// STORE MEDIA AS BASE64
// function storeMedia(files: { id: string; path: string }[]) {
//     let encodedFiles: { id: string; content: string }[] = []
//     files.forEach(({ id, path }) => {
//         let content = readFile(path, "base64")
//         encodedFiles.push({ id, content })
//     })
//     return encodedFiles
// }
