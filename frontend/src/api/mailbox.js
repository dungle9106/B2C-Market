import http from './http'

// "Hộp thư Shoppi": e-mails the platform sent to me (delivered by SMTP or kept here only)
export const myMailbox = ({ unread = false, q = '', page = 0, size = 20 } = {}) =>
  http.get('/mailbox', { params: { unread, q: q || undefined, page, size } })
export const openMail = (id) => http.get(`/mailbox/${id}`)
export const mailboxReadAll = () => http.post('/mailbox/read-all')
