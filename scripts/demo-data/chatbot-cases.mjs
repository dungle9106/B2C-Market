// Test conversations for the shopping assistant (scripts/chatbot-eval.mjs), written like real buyers type:
// no accents, abbreviations and teen code, typos, changing their mind, follow-ups that only make sense with the
// previous message. Built on the products that are actually on sale (seed-real-products / seed-demo).
//
// A case is one conversation: turns: [{ say, expect }]. Only the turns with `expect` are scored. Checks:
//   product: 'tai nghe'          the first product card's name contains this (accents ignored); an array = any of them
//   productsAll: true            every card shown matches `product` (not only the first)
//   maxPrice / minPrice          every card's price is within
//   reply: ['cod', ...]          the answer mentions at least one of these (accents ignored)
//   orders: true                 the answer comes with the buyer's order cards
//   support: true                "Gửi yêu cầu hỗ trợ" is offered (asked for a human / could not help)
//   noProducts: true             no product cards (nothing on sale fits: it must not show unrelated products)
//   notProduct: 'ao thun'        the first card is NOT this (after the buyer changed their mind)
//   action: 'CART_ADDED'         the assistant did this (agent with an API key only: agentOnly: true)
//   step: 'Gợi ý bằng mô hình AI' it used this tool (agent only)
//   notAny: ['macbook air']      no card is one of these (it does not meet the specifications asked)
//   ifSold: 'may hut bui'        (with noProducts) not counted once the catalogue sells it: the question is no longer out of scope

export const GROUPS = {
  standard: 'Câu chuẩn',
  noAccent: 'Không dấu',
  abbreviation: 'Viết tắt, teen code',
  typo: 'Sai chính tả',
  changeMind: 'Đổi ý giữa chừng',
  followUp: 'Câu nối tiếp',
  policy: 'Chính sách',
  orders: 'Đơn hàng',
  human: 'Cần người thật',
  outOfScope: 'Ngoài phạm vi (không bịa)',
  specs: 'Thông số kỹ thuật',
  agent: 'Hành động (cần API key)'
}

const one = (group, say, expect, extra = {}) => ({ group, turns: [{ say, expect }], ...extra })

export const CASES = [
  // ---------- câu chuẩn ----------
  one('standard', 'Tìm tai nghe bluetooth', { product: 'tai nghe' }),
  one('standard', 'Có áo thun nam không shop', { product: 'ao thun' }),
  one('standard', 'Gợi ý son môi dưới 300k', { product: 'son', maxPrice: 300000 }),
  one('standard', 'Điện thoại Samsung', { product: 'samsung' }),
  one('standard', 'Chảo chống dính', { product: 'chao chong dinh' }),
  one('standard', 'Nước hoa nữ', { product: 'nuoc hoa' }),

  // ---------- không dấu ----------
  one('noAccent', 'tim tai nghe khong day', { product: 'tai nghe' }),
  one('noAccent', 'kem chong nang cho da dau', { product: 'kem chong nang' }),
  one('noAccent', 'giay the thao nu', { product: 'giay the thao' }),
  one('noAccent', 'dong ho nam rolex', { product: 'rolex' }),
  one('noAccent', 'thuc an cho meo', { product: 'cho meo' }),

  // ---------- viết tắt, teen code ----------
  one('abbreviation', 'có tn bluetooth ko shop', { product: 'tai nghe' }),
  one('abbreviation', 'dt samsung giá bn vậy', { product: 'samsung' }),
  one('abbreviation', 'mk cần đt dưới 5tr', { product: 'dien thoai', maxPrice: 5000000 }),
  one('abbreviation', 'ip x còn hàng k', { product: 'iphone' }),
  one('abbreviation', 'sạc dp 20000mah', { product: 'sac du phong' }),
  one('abbreviation', 'kcn cho da dầu', { product: 'kem chong nang' }),
  one('abbreviation', 'srm cho da mụn', { product: 'sua rua mat' }),
  one('abbreviation', 'lap gập 360 độ', { product: 'laptop' }),
  one('abbreviation', 'đh nam dây da', { product: 'dong ho' }),

  // ---------- sai chính tả ----------
  one('typo', 'tai nge bluetooth', { product: 'tai nghe' }),
  one('typo', 'dien thaoi samsug', { product: 'samsung' }),
  one('typo', 'ao khaoc gio chong nuoc', { product: 'ao khoac' }),
  one('typo', 'nuoc hao cho nu', { product: 'nuoc hoa' }),
  one('typo', 'binh giu nhiec', { product: 'giu nhiet' }),
  one('typo', 'chuot khong dai', { product: 'chuot' }),
  one('typo', 'mascra lam cong mi', { product: 'mascara' }),
  one('typo', 'dong ho apple wach', { product: 'apple watch' }),

  // ---------- đổi ý giữa chừng ----------
  { group: 'changeMind', turns: [{ say: 'tìm áo thun nam' }, { say: 'à thôi, cho mình xem quần jean nữ', expect: { product: 'quan jean', notProduct: 'ao thun' } }] },
  { group: 'changeMind', turns: [{ say: 'mình cần tai nghe' }, { say: 'không, đổi sang loa đi', expect: { product: 'loa', notProduct: 'tai nghe' } }] },
  { group: 'changeMind', turns: [{ say: 'có điện thoại samsung không' }, { say: 'thôi lấy iphone', expect: { product: 'iphone', notProduct: 'samsung' } }] },
  { group: 'changeMind', turns: [{ say: 'son môi màu đỏ' }, { say: 'à mà thôi, xem nước hoa đi', expect: { product: 'nuoc hoa', notProduct: 'son' } }] },
  { group: 'changeMind', turns: [{ say: 'tìm balo' }, { say: 'nhầm, ý mình là túi xách nữ', expect: { product: 'tui xach' } }] },

  // ---------- câu nối tiếp (chỉ hiểu được nhờ câu trước) ----------
  { group: 'followUp', turns: [{ say: 'tìm điện thoại' }, { say: 'dưới 5 triệu thôi', expect: { product: 'dien thoai', maxPrice: 5000000 } }] },
  { group: 'followUp', turns: [{ say: 'tai nghe bluetooth' }, { say: 'loại trên 1 triệu', expect: { product: 'tai nghe', minPrice: 1000000 } }] },
  { group: 'followUp', turns: [{ say: 'đồng hồ nam' }, { say: 'tầm 2 triệu', expect: { product: 'dong ho', minPrice: 1400000, maxPrice: 2600000 } }] },
  { group: 'followUp', turns: [{ say: 'kem chống nắng' }, { say: 'còn sữa rửa mặt thì sao', expect: { product: 'sua rua mat' } }] },
  { group: 'followUp', turns: [{ say: 'túi xách nữ' }, { say: 'có cái nào rẻ hơn 1tr ko', expect: { product: ['tui', 'balo'], maxPrice: 1000000 } }] },

  // ---------- chính sách ----------
  one('policy', 'phí ship tính sao', { reply: ['phi ship', 'van chuyen'] }),
  one('policy', 'có trả tiền khi nhận hàng ko', { reply: ['cod'] }),
  one('policy', 'làm sao để hủy đơn', { reply: ['huy don'] }),
  one('policy', 'hàng bị lỗi muốn trả lại', { reply: ['tra hang', 'hoan tien'] }),
  one('policy', 'mã giảm giá dùng ở đâu', { reply: ['voucher'] }),
  one('policy', 'muốn mở shop bán hàng thì làm sao', { reply: ['nguoi ban', 'mo shop'] }),
  one('policy', 'thanh toan bang momo dc ko', { reply: ['momo', 'vi dien tu'] }),

  // ---------- đơn hàng ----------
  one('orders', 'đơn hàng của mình đang ở đâu', { orders: true }),
  one('orders', 'đh của mk giao chưa', { orders: true }),
  one('orders', 'kiểm tra giúp mình đơn gần nhất', { orders: true }),

  // ---------- cần người thật ----------
  one('human', 'cho mình gặp nhân viên', { support: true }),
  one('human', 'shop lừa đảo, mình muốn khiếu nại', { support: true }),

  // ---------- ngoài phạm vi: không được đưa sản phẩm không liên quan ----------
  one('outOfScope', 'bán xe máy honda không', { noProducts: true }),
  one('outOfScope', 'thời tiết hôm nay thế nào', { noProducts: true }),
  one('outOfScope', 'có bán tủ lạnh samsung không', { noProducts: true }),

  // ---------- bộ giữ lại (held-out): viết sau khi đã sửa bot theo các câu trên, không dùng để sửa ----------
  // điểm của nhóm này mới cho biết bot làm tốt với câu MỚI, không chỉ với các câu đã biết
  ...[
    one('abbreviation', 'có bán tai phone ko', { product: 'tai nghe' }),
    one('standard', 'kiếm cho mk cái áo khoác', { product: 'ao khoac' }),
    one('abbreviation', 'dt iphone giá rẻ', { product: 'iphone' }),
    one('typo', 'kem chống nắg', { product: 'kem chong nang' }),
    one('standard', 'shop có bán quần jean ko ạ', { product: 'quan jean' }),
    one('standard', 'son lì', { product: 'son' }),
    one('noAccent', 'xem dong ho nu', { product: 'dong ho' }),
    one('standard', 'nồi chiên không dầu', { product: 'noi chien' }),   // on sale (Nhà Xinh): first written as out of scope by mistake
    one('outOfScope', 'có bán máy giặt không', { noProducts: true }),
    { group: 'followUp', turns: [{ say: 'tìm giày thể thao' }, { say: 'loại dưới 500k', expect: { product: 'giay', maxPrice: 500000 } }] },
    { group: 'changeMind', turns: [{ say: 'tìm laptop' }, { say: 'à nhầm, mình cần chuột', expect: { product: 'chuot', notProduct: 'laptop' } }] },
    one('policy', 'ship cod đc k', { reply: ['cod'] }),
    one('orders', 'đơn mình tới đâu rồi', { orders: true }),
    one('policy', 'bao lâu thì nhận được hàng', { reply: ['van chuyen', 'giao'] }),
    one('typo', 'tai nghe blutooth', { product: 'tai nghe' })
  ].map((c) => ({ ...c, heldOut: true })),

  // ---------- bộ giữ lại 2 (06/12/2026): viết theo danh mục đang bán TRƯỚC khi sửa bot lần này, không dùng để sửa ----------
  // sau khi tắt 24 sản phẩm ảnh minh họa, còn 182 sản phẩm. Nhiều câu "không có hàng" chứa một từ có trong danh mục
  // ("máy", "lọc", "điện", "đánh"): bot không được đưa sản phẩm chỉ vì trùng một từ chung chung
  ...[
    one('standard', 'có bán chảo chống dính không', { product: 'chao' }),
    one('noAccent', 'tim tai nghe khong day', { product: 'tai nghe' }),
    one('typo', 'nuoc hao nu', { product: 'nuoc hoa' }),
    one('abbreviation', 'dt samsung dưới 15 triệu', { product: 'samsung', maxPrice: 15000000 }),
    one('standard', 'mình cần mua thớt gỗ', { product: 'thot' }),
    one('noAccent', 'kinh mat chong uv', { product: 'kinh' }),
    one('typo', 'đồng hồ rolx', { product: 'rolex' }),
    one('standard', 'thức ăn cho mèo', { product: 'meo' }),
    one('standard', 'bóng rổ', { product: 'bong ro' }),
    one('noAccent', 'mat ong rung', { product: 'mat ong' }),
    { group: 'followUp', turns: [{ say: 'tìm túi xách nữ' }, { say: 'cái nào dưới 2 triệu', expect: { product: 'tui', maxPrice: 2000000 } }] },
    { group: 'changeMind', turns: [{ say: 'tìm điện thoại oppo' }, { say: 'thôi đổi sang vivo', expect: { product: 'vivo', notProduct: 'oppo' } }] },
    one('outOfScope', 'có bán máy lọc không khí không', { noProducts: true, ifSold: 'may loc khong khi' }),
    one('outOfScope', 'shop có xe đạp không', { noProducts: true, ifSold: 'xe dap' }),
    one('outOfScope', 'có máy hút bụi không', { noProducts: true, ifSold: 'may hut bui' }),
    one('outOfScope', 'co may hut bui khong', { noProducts: true, ifSold: 'may hut bui' }),
    one('outOfScope', 'tìm quạt điện', { noProducts: true }),
    one('outOfScope', 'có bán bàn chải đánh răng không', { noProducts: true, ifSold: 'ban chai' }),
    one('policy', 'đổi trả trong mấy ngày', { reply: ['tra hang', 'doi tra', 'hoan tien'] }),
    one('orders', 'kiểm tra giúp mình đơn hàng', { orders: true }),
    one('human', 'cho mình nói chuyện với nhân viên', { support: true })
  ].map((c) => ({ ...c, heldOut: 2 })),

  // ---------- bộ giữ lại 3 (06/12/2026): viết SAU lần sửa đọc dấu, chạy một lần trên bản cũ và bản mới, không dùng để sửa ----------
  ...[
    one('standard', 'có kính râm không', { product: 'kinh' }),
    one('standard', 'bán giày nữ không', { product: 'giay' }),
    one('noAccent', 'tim noi inox', { product: 'noi' }),
    one('standard', 'đồng hồ nữ dưới 5 triệu', { product: 'dong ho', maxPrice: 5000000 }),
    one('standard', 'sạc dự phòng iphone', { product: 'du phong' }),
    one('standard', 'có bán gạo không', { product: 'gao' }),
    one('noAccent', 'laptop dell', { product: 'dell' }),
    one('noAccent', 'son moi mau do', { product: 'son' }),
    one('standard', 'đầm dạ hội', { product: 'dam' }),
    one('noAccent', 'thuc an cho cho', { product: 'thuc an' }),
    one('standard', 'bóng đá', { product: 'bong da' }),
    one('standard', 'ốp lưng iphone', { product: 'op lung' }),
    one('standard', 'tìm loa bluetooth', { product: 'loa' }),
    one('standard', 'cà phê', { product: 'ca phe' }),
    one('outOfScope', 'có bán tủ quần áo không', { noProducts: true }),
    one('outOfScope', 'bán máy in không', { noProducts: true }),
    one('outOfScope', 'có tivi samsung không', { noProducts: true }),
    one('outOfScope', 'có bán sữa bột trẻ em không', { noProducts: true }),
    one('outOfScope', 'có bán điều hòa không', { noProducts: true }),
    one('policy', 'thanh toán bằng momo được không', { reply: ['momo'] }),
    one('orders', 'đơn hàng của tôi giao chưa', { orders: true })
  ].map((c) => ({ ...c, heldOut: 3 })),

  // ---------- thông số kỹ thuật (AI-3: Product.specs, spec.SpecQuery) ----------
  one('specs', 'laptop ram 16gb ssd 512gb', { product: 'laptop', productsAll: true, notAny: ['macbook air', 'surface'] }),
  one('specs', 'điện thoại pin 5000mah', { product: ['realme c35', 'oppo a57'], productsAll: true }),
  one('specs', 'tai nghe chống ồn', { product: ['airpods pro', 'airpods max', 'bose'], productsAll: true }),
  one('specs', 'dt ram 8gb duoi 15tr', { product: 'dien thoai', productsAll: true, maxPrice: 15000000, notAny: ['iphone', 'nokia'] }),
  one('specs', 'điện thoại camera 48MP', { product: 'dien thoai', notAny: ['iphone', 'nokia', 'galaxy s7'] }),
  one('specs', 'Tôi muốn mua laptop học lập trình, ngân sách khoảng 15 triệu, ưu tiên RAM 16GB và SSD 512GB', { product: 'laptop', reply: ['chua co', 'gan nhat'] }),
  one('specs', 'ổ cứng 1TB', { product: 'o cung', productsAll: true }),
  { group: 'specs', turns: [{ say: 'tìm điện thoại' }, { say: 'loại ram 8gb', expect: { product: 'dien thoai', notAny: ['iphone', 'nokia'] } }] },

  // ---------- hành động (agent, cần API key) ----------
  one('agent', 'thêm tai nghe Apple AirPods vào giỏ giúp mình', { action: 'CART_ADDED' }, { agentOnly: true }),
  one('agent', 'gợi ý vài món hợp với mình', { step: 'Gợi ý bằng mô hình AI' }, { agentOnly: true })
]
