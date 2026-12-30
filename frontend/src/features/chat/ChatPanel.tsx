import { Lock, MessageSquare, Paperclip, Send, X } from 'lucide-react'
import { Fragment, useEffect, useId, useRef, useState, type ChangeEvent, type KeyboardEvent } from 'react'
import { inputClass } from '@/components/formField-props'
import { MessageText } from '@/components/MessageText'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { EmptyState } from '@/components/ui/empty-state'
import { ReportAbuseMenu } from '@/features/abuse/ReportAbuseMenu'
import { t } from '@/i18n/t'
import { formatDate, formatTime } from '@/lib/dates'
import { formatSize } from '@/lib/fileSize'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import {
  useChatMessages,
  useMarkRead,
  useSendAttachment,
  useSendMessage,
  type ChatMessage,
  type ChatTarget,
} from './chatApi'
import { Card } from '@/components/ui/card'

/** The upload rules an attachment is pre-checked against (AD-21, NFR-3). */
const MAX_FILE_BYTES = 10 * 1024 * 1024
const ACCEPTED = ['image/jpeg', 'image/png', 'image/gif', 'image/bmp', 'application/pdf', 'text/plain']
/**
 * The archives a Chat takes where its Job has no linked repository (R87, Story 26.7), by the file's name: a browser
 * often reports no type for one. The server reads the file's own bytes and decides.
 */
const ARCHIVE_EXTENSIONS = ['.zip', '.7z', '.rar', '.tar', '.gz', '.tgz', '.bz2', '.xz']

function isArchive(file: File): boolean {
  const name = file.name.toLowerCase()
  return ARCHIVE_EXTENSIONS.some((extension) => name.endsWith(extension))
}
const MAX_LINES = 6

/** On a phone Enter adds a line; on a fine pointer it sends (UX-DR40). */
function touchScreen(): boolean {
  return typeof window.matchMedia === 'function' && window.matchMedia('(pointer: coarse)').matches
}

/**
 * The conversation of JOB-4 and JOB-8 (FR-46, FR-77, UX-DR25, UX-DR40, UX-DR80): the newest 50
 * messages, "Xem tin cũ hơn", day separators, own messages on primary-soft bubbles, and the composer,
 * or a note in its place once the Chat is read-only. A message is sent as written, with no check of
 * what it says (Story 24.4a). Text is shown as text, never as markup, and each `https` link with its
 * domain ({@link MessageText}).
 */
export function ChatPanel({
  target,
  heading,
  audience,
  placeholder,
  empty = t('screen.chat.empty'),
  readOnlyNote,
  archives = false,
}: {
  target: ChatTarget
  heading: string
  /** Who can read the thread, in the header; empty until it is known. */
  audience: string
  placeholder: string
  empty?: string
  /** Shown in place of the composer when the Chat is read-only. */
  readOnlyNote?: string
  /** Whether an attachment may be an archive: the Job has no linked repository, so code comes this way (Story 26.7). */
  archives?: boolean
}) {
  const messages = useChatMessages(target)
  const markRead = useMarkRead(target)
  const pages = messages.data?.pages ?? []
  const items = [...pages].reverse().flatMap((page) => page.items)
  const newest = items.at(-1)?.id
  const newestMine = items.at(-1)?.mine
  // Older pages are not read out: TanStack ends their fetch in the same update that sets them, so the log stays off
  // past the commit that adds one, until its page count has settled.
  const [settledPages, setSettledPages] = useState(pages.length)
  useEffect(() => {
    const timer = window.setTimeout(() => setSettledPages(pages.length), 500)
    return () => window.clearTimeout(timer)
  }, [pages.length])
  const addingOlder = messages.isFetchingNextPage || pages.length > Math.max(settledPages, 1)
  const { mutate: read } = markRead
  const scroller = useRef<HTMLDivElement>(null)
  // Whether the reader is at, or within 80 px of, the end of the thread.
  const atEnd = useRef(true)
  useEffect(() => {
    if (newest) {
      read()
    }
  }, [newest, read])
  // A new newest message scrolls the thread to the bottom, unless the reader is further up and it is another's;
  // loading older ones above leaves the place as it is.
  useEffect(() => {
    const thread = scroller.current
    if (newest && thread && (atEnd.current || newestMine)) {
      thread.scrollTop = thread.scrollHeight
    }
  }, [newest, newestMine])
  return (
    <Card as="section"
      aria-label={t('screen.chat.message')}
      className="flex w-full flex-col gap-3.5"
    >
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border pb-3">
        <h2 className="text-h3">{heading}</h2>
        {audience && (
          <p className="flex items-center gap-1.5 text-caption text-muted-foreground">
            <Lock aria-hidden="true" className="size-4" />
            {audience}
          </p>
        )}
      </div>
      <RegionState query={messages} skeleton={<Skeleton className="h-48 w-full" />}>
        {/* The thread scrolls on its own, at most about two thirds of the window tall, so the composer stays in view
            under the Job header; it is focusable so the keyboard can scroll it. */}
        <div
          ref={scroller}
          role="region"
          aria-label={t('screen.chat.thread')}
          tabIndex={0}
          onScroll={(event) => {
            const thread = event.currentTarget
            atEnd.current = thread.scrollHeight - thread.scrollTop - thread.clientHeight <= 80
          }}
          className="-mx-1 flex max-h-[min(65dvh,40rem)] min-h-48 flex-col gap-3 overflow-y-auto overscroll-contain px-1"
        >
          {messages.hasNextPage && (
            <Button
              type="button"
              variant="ghost"
              size="compact"
              className="self-center"
              disabled={messages.isFetchingNextPage}
              onClick={() => void messages.fetchNextPage()}
            >
              {t('screen.chat.older')}
            </Button>
          )}
          {/* The log is there before the first message, so that one is announced too; older pages are not. */}
          <div role="log" aria-live={addingOlder ? 'off' : undefined}>
            {items.length === 0 ? (
              <EmptyState bare compact icon={MessageSquare} title={readOnlyNote ? t('screen.chat.emptyReadOnly') : empty} />
            ) : (
              <ol className="flex flex-col gap-3">
                {items.map((message, index) => {
                  const day = dayLabel(message.sentAt)
                  const separator = index === 0 || dayLabel(items[index - 1].sentAt) !== day
                  return (
                    <Fragment key={message.id}>
                      {separator && <li className="text-center text-caption text-muted-foreground">{day}</li>}
                      <Bubble message={message} kind={target.kind === 'job' ? 'JOB_CHAT_MESSAGE' : 'CREW_CHAT_MESSAGE'} />
                    </Fragment>
                  )
                })}
              </ol>
            )}
          </div>
        </div>
      </RegionState>
      <hr className="border-border" />
      {readOnlyNote ? (
        <p className="rounded-md bg-muted px-3 py-2.5 text-body-sm text-muted-foreground">{readOnlyNote}</p>
      ) : (
        <Composer target={target} placeholder={placeholder} archives={archives} />
      )}
    </Card>
  )
}

function dayLabel(instant: string): string {
  const day = formatDate(instant)
  if (day === formatDate(new Date().toISOString())) {
    return t('screen.chat.today')
  }
  if (day === formatDate(new Date(Date.now() - 86_400_000).toISOString())) {
    return t('screen.chat.yesterday')
  }
  return day
}

/** One message; another person's carries "Báo cáo vi phạm" in its "…" menu (FR-69). */
function Bubble({ message, kind }: { message: ChatMessage; kind: 'JOB_CHAT_MESSAGE' | 'CREW_CHAT_MESSAGE' }) {
  return (
    <li className={cn('flex flex-col gap-1', message.mine ? 'items-end' : 'items-start')}>
      <div className="flex items-center gap-1">
        <p className="text-caption text-muted-foreground">
          {t('screen.chat.meta', { name: message.mine ? t('screen.chat.you') : message.author, time: formatTime(message.sentAt) })}
        </p>
        {!message.mine && (
          <ReportAbuseMenu
            targets={[{ kind, targetId: message.id }]}
            label={t('screen.report.messageMore', { name: message.author })}
          />
        )}
      </div>
      <div
        className={cn(
          'flex max-w-[80%] flex-col gap-1.5 rounded-xl px-3.5 py-2 text-body-sm',
          // The corner beside the writer is tighter, like a speech bubble's tail.
          message.mine ? 'rounded-br-sm bg-primary-soft' : 'rounded-bl-sm bg-muted',
        )}
      >
        {message.body && (
          <p className="wrap-anywhere whitespace-pre-wrap">
            <MessageText text={message.body} />
          </p>
        )}
        {message.attachment && (
          <a
            href={`/api/v1/files/${message.attachment.fileId}`}
            className="flex w-fit items-center gap-1.5 text-primary underline-offset-4 hover:underline"
          >
            <Paperclip aria-hidden="true" className="size-4" />
            <span className="break-all">{message.attachment.name}</span>
            <span className="text-caption text-muted-foreground">{formatSize(message.attachment.size)}</span>
          </a>
        )}
      </div>
    </li>
  )
}

/** The composer (UX-DR40): 1 to 6 lines, Enter per pointer, the attach pre-check, and the icon send button. */
function Composer({ target, placeholder, archives }: { target: ChatTarget; placeholder: string; archives: boolean }) {
  const ids = useId()
  const text = useRef<HTMLTextAreaElement>(null)
  const fileInput = useRef<HTMLInputElement>(null)
  const [body, setBody] = useState('')
  const [file, setFile] = useState<File>()
  const send = useSendMessage(target)
  const attach = useSendAttachment(target)
  const toasts = useToasts()
  const touch = touchScreen()
  const pending = send.isPending || attach.isPending

  useEffect(() => {
    const area = text.current
    if (!area) {
      return
    }
    area.style.height = 'auto'
    area.style.overflowY = 'hidden'
    // An empty field keeps the height of its one line: its placeholder never grows it.
    if (body === '') {
      return
    }
    const style = getComputedStyle(area)
    const line = Number.parseFloat(style.lineHeight) || 22
    const padding = (Number.parseFloat(style.paddingTop) || 0) + (Number.parseFloat(style.paddingBottom) || 0)
    // The height set here holds the borders too (`box-sizing: border-box`), which `scrollHeight` leaves out.
    const border = area.offsetHeight - area.clientHeight
    const most = line * MAX_LINES + padding
    const wanted = area.scrollHeight
    area.style.height = `${Math.min(wanted, most) + border}px`
    // Back to the default: a field that gets narrower later, as a phone turned upright, then scrolls to its last lines.
    area.style.overflowY = ''
  }, [body])

  const submit = () => {
    const done = {
      onSuccess: () => {
        setBody('')
        setFile(undefined)
        text.current?.focus()
      },
      onError: (error: unknown) => toasts.error(problemMessage(error, { module: 'chat' }).text),
    }
    if (file) {
      attach.mutate({ file, body: body.trim() }, done)
    } else if (body.trim() !== '') {
      send.mutate({ body: body.trim() }, done)
    }
  }

  const onKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.key === 'Enter' && !event.shiftKey && !touch && !event.nativeEvent.isComposing) {
      event.preventDefault()
      submit()
    }
  }

  const pick = (event: ChangeEvent<HTMLInputElement>) => {
    const chosen = event.target.files?.[0]
    event.target.value = ''
    if (!chosen) {
      return
    }
    if (chosen.size > MAX_FILE_BYTES) {
      toasts.error(t('screen.chat.fileTooLarge'))
      return
    }
    if (!ACCEPTED.includes(chosen.type) && !(archives && isArchive(chosen))) {
      toasts.error(t(archives ? 'screen.chat.fileTypeArchives' : 'screen.chat.fileType'))
      return
    }
    setFile(chosen)
  }

  return (
    <div className="flex flex-col gap-1.5">
      {file && (
        <p className="flex w-fit items-center gap-2 rounded-md bg-muted px-2 py-1 text-caption">
          <Paperclip aria-hidden="true" className="size-4" />
          <span className="break-all">{file.name}</span>
          <span className="text-muted-foreground">{formatSize(file.size)}</span>
          <button
            type="button"
            aria-label={t('screen.chat.removeFile', { name: file.name })}
            onClick={() => setFile(undefined)}
            className="inline-flex size-tap-min shrink-0 items-center justify-center rounded text-muted-foreground hover:bg-background md:size-8"
          >
            <X aria-hidden="true" className="size-4" />
          </button>
        </p>
      )}
      <div className="flex items-end gap-2">
        <Button
          type="button"
          variant="ghost"
          className="px-2"
          aria-label={t('screen.chat.attach')}
          onClick={() => fileInput.current?.click()}
        >
          <Paperclip aria-hidden="true" />
        </Button>
        <input
          ref={fileInput}
          type="file"
          accept={(archives ? [...ACCEPTED, ...ARCHIVE_EXTENSIONS] : ACCEPTED).join(',')}
          className="hidden"
          onChange={pick}
          tabIndex={-1}
        />
        <textarea
          ref={text}
          id={`${ids}-message`}
          rows={1}
          value={body}
          maxLength={4000}
          onChange={(event) => setBody(event.target.value)}
          onKeyDown={onKeyDown}
          aria-label={t('screen.chat.message')}
          aria-describedby={`${ids}-hint`}
          placeholder={placeholder}
          className={cn(inputClass, 'min-w-0 grow resize-none placeholder:truncate')}
        />
        <Button
          type="button"
          aria-label={t('screen.chat.send')}
          className="px-3.5"
          disabled={pending || (body.trim() === '' && !file)}
          onClick={submit}
        >
          <Send aria-hidden="true" />
        </Button>
      </div>
      <p id={`${ids}-hint`} className="text-caption text-muted-foreground">
        {t(touch ? 'screen.chat.hintTouch' : 'screen.chat.hintDesktop')}
        {archives && ` ${t('screen.chat.hintArchives')}`}
      </p>
    </div>
  )
}
