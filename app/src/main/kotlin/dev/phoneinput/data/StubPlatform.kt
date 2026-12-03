// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.data

import app.nectarlink.core.*

/**
 * The NectarLink core's view of this phone. Phone Input only *sends* input to
 * PCs, so everything a PC could ask this phone to do (ring, clipboard, photos,
 * calls, files, mirroring, unlocking…) says no or does nothing. The UniFFI
 * interface has no default methods, hence one line per method.
 */
class StubPlatform : Platform {

    override fun `startRinging`() {}
    override fun `stopRinging`() {}
    override fun `dismissNotification`(key: kotlin.String) {}
    override fun `runNotificationAction`(key: kotlin.String, action: kotlin.String, reply: kotlin.String?) {}
    override fun `setClipboard`(text: kotlin.String): kotlin.Boolean = false
    override fun `setClipboardRich`(text: kotlin.String, html: kotlin.String?, rtf: kotlin.String?): kotlin.Boolean = false
    override fun `setClipboardPrivate`(text: kotlin.String): kotlin.Boolean = false
    override fun `clearClipboardPrivate`(text: kotlin.String) {}
    override fun `setClipboardImage`(mime: kotlin.String, bytes: kotlin.ByteArray): kotlin.Boolean = false
    override fun `mediaCommand`(player: kotlin.String, action: MediaAction, position: kotlin.ULong?) {}
    override fun `adbMayBeConnected`(): kotlin.Boolean = false
    override fun `openLink`(fromId: kotlin.String, url: kotlin.String): kotlin.Boolean = false
    override fun `watchOffered`(fromId: kotlin.String, player: kotlin.String, title: kotlin.String?, file: WatchFileOffer?): kotlin.Boolean = false
    override fun `taskNotify`(fromId: kotlin.String, task: TaskNotify): kotlin.Boolean = false
    override fun `openPhoto`(id: kotlin.String, shows: List<kotlin.String>): FileToSend? = null
    override fun `photoAlbums`(): List<PhotoAlbum> = emptyList()
    override fun `photoList`(album: kotlin.String?, before: kotlin.Long?, beforeId: kotlin.String, limit: kotlin.UInt): List<PhotoItem> = emptyList()
    override fun `photoThumbs`(ids: List<kotlin.String>): List<PhotoThumb> = emptyList()
    override fun `photoDelete`(ids: List<kotlin.String>): kotlin.UInt = 0u
    override fun `callCommand`(id: kotlin.String, command: CallCommand): kotlin.Boolean = false
    override fun `callLog`(before: kotlin.Long?, limit: kotlin.UInt): List<CallLogEntry> = emptyList()
    override fun `callDial`(number: kotlin.String): kotlin.Boolean = false
    override fun `callSims`(): List<CallSim> = emptyList()
    override fun `callDialOn`(number: kotlin.String, sim: kotlin.String): kotlin.Boolean = false
    override fun `contacts`(query: kotlin.String?, offset: kotlin.UInt, limit: kotlin.UInt): List<Contact> = emptyList()
    override fun `diagFacts`(): ReportDevice? = null
    override fun `mirrorRequested`(pcId: kotlin.String, options: MirrorOptions): kotlin.Boolean = false
    override fun `appUninstallRequested`(pcId: kotlin.String, pkg: kotlin.String): kotlin.Boolean = false
    override fun `mirrorStopRequested`(pcId: kotlin.String, session: kotlin.UInt) {}
    override fun `mirrorKeyframeRequested`(pcId: kotlin.String, session: kotlin.UInt) {}
    override fun `mirrorResizeRequested`(pcId: kotlin.String, session: kotlin.UInt, width: kotlin.UInt, height: kotlin.UInt, zoom: kotlin.UInt) {}
    override fun `mirrorPowerRequested`(pcId: kotlin.String, stayAwake: kotlin.Boolean, screenOff: kotlin.Boolean) {}
    override fun `mirrorRotateRequested`(pcId: kotlin.String, landscape: kotlin.Boolean) {}
    override fun `mirrorSoundRequested`(pcId: kotlin.String, on: kotlin.Boolean) {}
    override fun `mirrorVolumeChanged`(pcId: kotlin.String, level: kotlin.UByte) {}
    override fun `mirrorInput`(pcId: kotlin.String, session: kotlin.UInt, input: MirrorInputEvent) {}
    override fun `pointerEnter`(pcId: kotlin.String, edge: kotlin.String, y: kotlin.Float): PointerScreen? = null
    override fun `pointerMove`(pcId: kotlin.String, dx: kotlin.Int, dy: kotlin.Int, buttons: kotlin.UByte, wheel: kotlin.Byte) {}
    override fun `pointerWhere`(pcId: kotlin.String): PointerPosition? = null
    override fun `pointerLeave`(pcId: kotlin.String) {}
    override fun `webcamRequested`(pcId: kotlin.String, options: WebcamOptions): kotlin.Boolean = false
    override fun `webcamStopRequested`(pcId: kotlin.String) {}
    override fun `micRequested`(pcId: kotlin.String): kotlin.Boolean = false
    override fun `micStopRequested`(pcId: kotlin.String) {}
    override fun `callAudioRequested`(pcId: kotlin.String, callId: kotlin.String): kotlin.Boolean = false
    override fun `callAudioStopRequested`(pcId: kotlin.String) {}
    override fun `webcamKeyframeRequested`(pcId: kotlin.String) {}
    override fun `cameraCaptureRequested`(pcId: kotlin.String, requestId: kotlin.String, mode: kotlin.String): kotlin.Boolean = false
    override fun `cameraCaptureCancelled`(pcId: kotlin.String, requestId: kotlin.String) {}
    override fun `phoneApps`(): List<PhoneApp> = emptyList()
    override fun `smsThreads`(limit: kotlin.UInt): List<SmsThread> = emptyList()
    override fun `smsMessages`(thread: kotlin.String, before: kotlin.Long?, limit: kotlin.UInt): List<SmsMessage> = emptyList()
    override fun `smsSend`(to: List<kotlin.String>, body: kotlin.String): kotlin.Boolean = false
    override fun `sendSmsWithAttachments`(to: List<kotlin.String>, body: kotlin.String, attachments: List<SmsAttachment>): kotlin.Boolean = false
    override fun `smsSims`(): List<CallSim> = emptyList()
    override fun `smsSendOn`(to: List<kotlin.String>, body: kotlin.String, attachments: List<SmsAttachment>, sim: kotlin.String): kotlin.Boolean = false
    override fun `smsMarkRead`(thread: kotlin.String): kotlin.Boolean = false
    override fun `smsPart`(id: kotlin.String): SmsPartData? = null
    override fun `setPhoneToggle`(id: kotlin.String, value: PhoneToggleValue): kotlin.Boolean = false
    override fun `unlockWrap`(pc: kotlin.String, pcName: kotlin.String, userName: kotlin.String, user: kotlin.String, key: kotlin.ByteArray): kotlin.ByteArray = throw UnsupportedOperationException("Phone Input doesn't unlock PCs")
    override fun `unlockUnwrap`(pc: kotlin.String, pcName: kotlin.String, userName: kotlin.String, user: kotlin.String, wrapped: kotlin.ByteArray): kotlin.ByteArray = throw UnsupportedOperationException("Phone Input doesn't unlock PCs")
    override fun `unlockForget`(pc: kotlin.String, user: kotlin.String?) {}
    override fun `linuxUnlockEnroll`(pc: kotlin.String, pcName: kotlin.String, userName: kotlin.String, uid: kotlin.UInt, timeoutMs: kotlin.ULong, attempt: LinuxUnlockAttempt): kotlin.ByteArray = throw UnsupportedOperationException("Phone Input doesn't unlock PCs")
    override fun `linuxUnlockSign`(pc: kotlin.String, uid: kotlin.UInt, transcript: kotlin.ByteArray, attempt: LinuxUnlockAttempt): kotlin.ByteArray = throw UnsupportedOperationException("Phone Input doesn't unlock PCs")
    override fun `linuxUnlockForget`(pc: kotlin.String, uid: kotlin.UInt?) {}
    override fun `storageList`(path: kotlin.String): List<StorageEntry> = emptyList()
    override fun `storageOpenRead`(path: kotlin.String): StorageReadFile = throw UnsupportedOperationException("Phone Input doesn't do this")
    override fun `storageWrite`(path: kotlin.String, stagedPath: kotlin.String, modified: kotlin.Long?): StorageWriteDone = throw UnsupportedOperationException("Phone Input doesn't do this")
    override fun `storageMkdir`(path: kotlin.String) {}
    override fun `storageRename`(from: kotlin.String, to: kotlin.String) {}
    override fun `storageDelete`(path: kotlin.String, confirmed: kotlin.Boolean) {}
    override fun `deviceInput`(peer: kotlin.String, input: DeviceInput): kotlin.Boolean = false
}
