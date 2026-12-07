import http from './http'

// "Shoppi Xu" (backend CoinController)
export const myCoins = () => http.get('/buyer/coins')   // { balance, checkedInToday, streak, todayReward, rewards, earnPercent, maxSpendPercent }
export const checkIn = () => http.post('/buyer/coins/check-in')
export const coinHistory = (page = 0, size = 20) => http.get('/buyer/coins/history', { params: { page, size } })

// "Vi ShoppiPay" and "Hang thanh vien" (backend ShoppiPayController)
export const myWallet = () => http.get('/buyer/wallet')
export const topUpWallet = (amount) => http.post('/buyer/wallet/top-up', { amount })
// real top-up through VNPay (when the admin configured it): { url, txnRef, amount, expiresAt }
export const topUpWalletVnpay = (amount) => http.post('/buyer/wallet/top-up/vnpay', { amount })
export const getTopUp = (txnRef) => http.get(`/buyer/wallet/top-ups/${txnRef}`)
export const walletHistory = (page = 0, size = 20) => http.get('/buyer/wallet/history', { params: { page, size } })
export const myMembership = () => http.get('/buyer/membership')

// "Vong quay may man" (backend LuckySpinController): one free turn a day
export const luckySpinStatus = () => http.get('/buyer/lucky-spin')
export const luckySpin = () => http.post('/buyer/lucky-spin')
