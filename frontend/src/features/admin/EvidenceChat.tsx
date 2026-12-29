import type { ReactNode } from 'react'
import { MessageText } from '@/components/MessageText'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { Button } from '@/components/ui/button'
import { t } from '@/i18n/t'
import { formatDayMonthTime } from '@/lib/dates'
import { problemMessage } from '@/lib/problemMessage'
import type { useJobChatEvidence } from './disputeEvidenceApi'

/** One chat message as evidence: who, when, what was typed, and the name of a file sent with it. */
export function EvidenceMessage({
  author,
  sentAt,
  body,
  attachmentName,
}: {
  author: string
  sentAt: string
  body: string
  attachmentName?: string
}) {
  return (
    <li className="flex flex-col gap-0.5 rounded-md bg-muted p-3">
      <p className="text-caption text-muted-foreground wrap-anywhere">
        {author} · {formatDayMonthTime(sentAt)}
      </p>
      <p className="wrap-anywhere whitespace-pre-line">
        <MessageText text={body} />
      </p>
      {attachmentName && <p className="text-caption wrap-anywhere">{attachmentName}</p>}
    </li>
  )
}

/**
 * A chat read as evidence: the newest page first, and "Xem tin cũ hơn" while the server has older ones, each page one
 * audited read, so that a part of a chat is never read as the whole of it.
 */
export function EvidenceChat({ chat, empty }: { chat: ReturnType<typeof useJobChatEvidence>; empty: ReactNode }) {
  // Each older page was read after the newer one, and stands above it.
  const messages = [...(chat.data?.pages ?? [])].reverse().flatMap((page) => page.items)
  return (
    <RegionState query={chat} skeleton={<Skeleton className="h-32 w-full" />}>
      {chat.data && messages.length === 0 && empty}
      {chat.hasNextPage && (
        <Button
          type="button"
          variant="secondary"
          size="compact"
          className="mb-2 self-start"
          disabled={chat.isFetchingNextPage}
          onClick={() => void chat.fetchNextPage()}
        >
          {t('screen.chat.older')}
        </Button>
      )}
      {chat.isFetchNextPageError && (
        <p role="alert" className="mb-2 text-destructive wrap-anywhere">
          {problemMessage(chat.error).text}
        </p>
      )}
      <ul className="flex flex-col gap-2">
        {messages.map((message) => (
          <EvidenceMessage
            key={message.id}
            author={message.author}
            sentAt={message.sentAt}
            body={message.body}
            attachmentName={message.attachment?.name}
          />
        ))}
      </ul>
    </RegionState>
  )
}
