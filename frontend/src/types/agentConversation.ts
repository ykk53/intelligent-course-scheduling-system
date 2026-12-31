import type { AgentPendingAction, AgentEvidence, AgentChatResult, AgentChoice } from '@/api/services/agent.service'

export interface ConversationScope {
  username: string
  semester: string
}

export interface ConversationMessage {
  id: string
  role: 'user' | 'assistant'
  content: string
  html: string
  details?: string
  detailsHtml?: string
  createdAt: number
  status: 'pending' | 'complete' | 'error' | 'interrupted' | 'cancelled'
  requestId?: string
  provider?: string
  model?: string
  runtimeStatus?: AgentChatResult['runtimeStatus']
  evidence?: AgentEvidence[]
  choice?: AgentChoice
  action?: AgentPendingAction
  actionStatus?: 'pending' | 'applying' | 'confirmed' | 'cancelled' | 'superseded' | 'interrupted'
  actionError?: string
}

export interface ConversationSnapshot extends ConversationScope {
  version: 1
  sessionId: string
  draft: string
  open: boolean
  messages: ConversationMessage[]
}
