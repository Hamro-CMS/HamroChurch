import fs from "fs"
import path from "path"
import { uid } from "uid"

const RETRYABLE_FS_ERRORS = new Set(["EBUSY", "EPERM", "EACCES", "EMFILE", "ENFILE"])
let hymnWriteQueue: Promise<any> = Promise.resolve()

export function enqueueHymnWrite<T>(task: () => Promise<T>): Promise<T> {
    const next = hymnWriteQueue.then(task, task)
    hymnWriteQueue = next.catch(() => {})
    return next
}

async function delayMs(ms: number) {
    await new Promise((resolve) => setTimeout(resolve, ms))
}

export async function readTextFileSafeAsync(filePath: string): Promise<string> {
    try {
        const text = await fs.promises.readFile(filePath, "utf8")
        return text.charCodeAt(0) === 0xfeff ? text.slice(1) : text
    } catch (error: any) {
        if (error?.code === "ENOENT") return ""
        throw error
    }
}

export async function writeTextFileSafeAsync(filePath: string, content: string): Promise<void> {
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
