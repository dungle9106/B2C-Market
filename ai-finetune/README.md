# AI tự huấn luyện của Shoppi: mô hình ngôn ngữ

Thư mục này có hai phần:

| Phần | Làm gì | Chạy ở đâu | Trạng thái |
|---|---|---|---|
| **A. Hiểu câu hỏi + đọc thông số** (`data/`, `notebooks/nlu_qwen_lora.ipynb`) | So sánh LLM nhỏ tinh chỉnh với mô hình scikit-learn đang chạy thật | Colab (GPU T4) | Notebook sẵn sàng, chưa chạy (máy dev không có GPU/PyTorch) |
| **B. Vistral-7B trả lời tư vấn** (`scripts/01–04`) | Tinh chỉnh LLM 7B để thay API trả lời chatbot | Colab/Kaggle (GPU) | Như mô tả bên dưới |

## A. Hiểu câu hỏi người mua và đọc thông số mô tả

Hai nhiệm vụ này **đang chạy thật** bằng mô hình tự huấn luyện trong `review-ai-service/app/nlu.py`
(scikit-learn trên CPU, khoảng 5 ms/câu):

1. **Hiểu câu hỏi**: "đt pin 5 nghìn mAh dưới 4tr5" → danh mục *Điện thoại*, `battery_mah=5000`, `price_max=4500000`.
   Chatbot dùng kết quả để lọc theo thông số/giá mà luật bỏ sót và ưu tiên đúng danh mục.
2. **Đọc thông số mô tả**: nút "🤖 AI điền thông số" của người bán. Mô hình biết "Camera trước 12MP" không phải camera
   chính, "Sạc nhanh 33W" không phải công suất máy, "5.000 mAh" là 5000.

Huấn luyện và chấm điểm:

```bash
cd review-ai-service
python train_from_db.py nlu specs      # đọc sản phẩm trong DB, sinh dữ liệu, huấn luyện, so với luật, lưu models/
```

Lệnh này cũng ghi **`ai-finetune/data/*.jsonl`**: cùng các tập train / val / test để notebook LLM dùng lại, nên hai cách
được chấm trên đúng một bộ đề:

| File | Nội dung |
|---|---|
| `queries_train/val.jsonl` | Câu hỏi sinh từ tên, hãng, danh mục của mọi sản phẩm, viết như người mua (không dấu, viết tắt, "5 củ", "1tr5") |
| `queries_test_seen.jsonl` | Sản phẩm chưa từng thấy, cách viết đã học |
| `queries_test_unseen.jsonl` | Sản phẩm chưa từng thấy **và** cách viết chưa từng học (đo khả năng tổng quát) |
| `queries_handwritten.jsonl` | 141 câu viết tay, không sinh tự động (`app/nlu_cases.py`) |
| `specs_*.jsonl` | Tương tự cho mô tả sản phẩm (25 mô tả viết tay) |

Tập val có một nhóm cách viết riêng (không có trong train lẫn test) để chọn **cách kết hợp với luật**: chỉ luật /
luật trước, mô hình bù / mô hình trước / chỉ mô hình. Mô hình không hơn luật thì backend không dùng. Câu hỏi trong bộ
kiểm thử chatbot (`scripts/demo-data/chatbot-cases.mjs`) không bao giờ được sinh vào dữ liệu huấn luyện.

Kết quả hiện tại: xem `review-ai-service/reports/summary.md` (mục "Hiểu câu hỏi" và "Đọc thông số").

### Notebook LLM (`notebooks/nlu_qwen_lora.ipynb`)

Tinh chỉnh **Qwen2.5-0.5B-Instruct + LoRA** cho cả hai nhiệm vụ (đầu ra JSON), chấm bằng **cùng hàm F1** với
scikit-learn. Mở trên Colab → GPU T4 → tải 10 file `data/*.jsonl` lên → Run all (~20–30 phút). Tải
`llm_results.json` về đặt vào `ai-finetune/data/`, rồi chạy lại `python train_from_db.py nlu specs`: `summary.md` sẽ có
thêm dòng LLM để so sánh.

Câu hỏi cho báo cáo: LLM nhỏ có hơn mô hình CPU trên *cách viết chưa học* và *câu viết tay* không, và có đáng chi phí
GPU (độ trễ, hạ tầng) không? Nếu không hơn rõ, mô hình CPU là lựa chọn đúng cho bản chạy thật.

---

### Notebook PhoBERT (`notebooks/phobert_sentiment.ipynb`)

Phân loại cảm xúc đánh giá (Tích cực / Trung lập / Tiêu cực) bằng **PhoBERT tinh chỉnh**, để so với Naive Bayes, hồi quy
logistic và SVM của `python train_from_db.py sentiment` (`review-ai-service/app/sentiment_bench.py`):

- Dữ liệu công khai `p-storm/vietnamese-electronics-product-reviews` (Apache-2.0): huấn luyện trên Điện Máy Xanh,
  test trên Thế Giới Di Động (đã bỏ câu trùng). Cách chia giống hệt bên scikit-learn: 20 999 / 3 706 / 3 057 câu.
- Chạy trên Colab với GPU T4, khoảng 20-30 phút; tách từ bằng `underthesea`.
- Tải `phobert_sentiment.json` về, chép vào `ai-finetune/data/`, chạy lại `python train_from_db.py sentiment`:
  `reports/summary.md` có thêm dòng PhoBERT trong bảng so sánh.

PhoBERT không chạy trên server của Shoppi (cần GPU, nặng khoảng 500 MB); nó là thực nghiệm để trả lời câu hỏi
"mô hình transformer hơn mô hình cổ điển bao nhiêu trên cùng dữ liệu".

## B. Fine-tuning Vistral-7B-Chat cho trợ lý mua sắm


Day la phan "tu train AI" cua do an: fine-tune model Vistral-7B-Chat (model
tieng Viet mo nguon, dua tren Mistral-7B) bang ky thuat LoRA/QLoRA de model
tra loi tot hon ve catalog san pham cua san.

## Vi sao lam theo huong nay (doc truoc khi bat dau)

- **Khong train tu dau.** Train mot LLM 7B tu con so 0 can hang ty token du
  lieu va cum GPU - khong kha thi cho do an. Thay vao do, ta lay mot model da
  duoc huan luyen san (Vistral-7B, da gioi tieng Viet) roi **fine-tune** them
  mot lop nho (LoRA adapter) de no chuyen ve nghiep vu tu van san pham.
- **LoRA/QLoRA** chi train ~1-2% tong so tham so cua model (adapter nho vai
  tram MB) thay vi toan bo 7 ty tham so - day la ky thuat giup fine-tune kha
  thi tren GPU mien phi (Colab/Kaggle) thay vi can data center.
- **So sanh voi chatbot dung API (da co san trong project):** chatbot API
  (GPT-4o-mini + RAG) van la lua chon **on dinh nhat cho ban deploy chinh
  thuc**. Phan fine-tune nay la **minh chung ky thuat bo sung** cho thay
  nhom co the tu huan luyen model that su - dung `app.ai.provider` de chuyen
  qua lai giua 2 huong ma khong doi code.

## Quy trinh (chay tren Google Colab hoac Kaggle - CAN GPU)

```
scripts/
├── 01_generate_dataset.py    Tao du lieu train tu DB that + sinh them bang OpenAI (tuy chon)
├── 02_finetune_vistral.py    Fine-tune Vistral-7B bang QLoRA (4-bit, chay duoc tren T4 free)
├── 03_evaluate.py            So sanh cau tra loi truoc/sau fine-tune (bang chung cho bao cao)
└── 04_merge_and_push.py      Gop LoRA vao model goc, day len Hugging Face Hub
```

Sau khi chay xong 4 buoc tren, lam theo `DEPLOY_HF_ENDPOINT.md` de dua model
len chay online (co tra phi, xem chi tiet chi phi trong file do).

### Buoc 0: Cai dat (tren Colab)

```python
!pip install -r requirements.txt
```

### Buoc 1: Sinh du lieu huan luyen

```bash
export MARKETPLACE_DB_DSN="postgresql://user:pass@host:5432/marketplace"
export OPENAI_API_KEY="sk-..."   # tuy chon, de sinh them du lieu da dang
python scripts/01_generate_dataset.py
```

Output: `data/train.jsonl` va `data/eval.jsonl`.

**Luu y quan trong:** ket qua fine-tune chi tot khi database co **du san
pham that** (it nhat vai chuc san pham voi mo ta day du). Neu database con
trong hoac it du lieu, hay dang vai chuc san pham mau truoc (qua giao dien
seller cua chinh project) roi moi chay buoc nay.

### Buoc 2: Fine-tune

```bash
python scripts/02_finetune_vistral.py
```

Mat khoang 30-90 phut tren GPU T4 (Colab free tier), tuy vao so luong du
lieu. Ket qua: adapter LoRA luu tai `vistral-marketplace-lora/`.

### Buoc 3: Danh gia (bang chung cho bao cao)

```bash
python scripts/03_evaluate.py
```

Xem ket qua trong `data/eval_results.json` - chon 3-5 vi du ro rang (cau tra
loi truoc vs sau fine-tune) de dua vao slide bao ve.

### Buoc 4: Merge va day len Hugging Face Hub

```bash
huggingface-cli login   # dan token co quyen "write" tu huggingface.co/settings/tokens
export HF_REPO_ID="ten-cua-ban/vistral-marketplace-merged"
python scripts/04_merge_and_push.py
```

### Buoc 5: Deploy online (co phi)

Xem `DEPLOY_HF_ENDPOINT.md` - phan quan trong nhat can doc ky truoc khi tao
endpoint that su (co lien quan den chi phi thuc te).

## Viet gi vao bao cao / noi gi khi bao ve

- **Kien truc:** Base model (Vistral-7B-Chat, mo nguon) + LoRA fine-tuning
  tren dataset rieng cua san (ket hop du lieu that tu catalog + sinh them
  bang LLM de tang da dang cau hoi).
- **Ky thuat:** QLoRA (4-bit quantization + LoRA) - giai thich duoc vi sao
  chon ky thuat nay (kha thi tren GPU mien phi, chi train ~1-2% tham so).
- **Danh gia:** so sanh truoc/sau fine-tune bang keyword-overlap score +
  vi du cu the - trung thuc ve gioi han cua phuong phap danh gia nay (khong
  phai benchmark hoc thuat chinh thong, la cach danh gia don gian, de giai
  thich, phu hop pham vi do an).
- **Trien khai:** Hugging Face Inference Endpoint voi scale-to-zero - giai
  thich duoc tai sao chon scale-to-zero (kiem soat chi phi) va danh doi
  (do tre khi model "thuc day" sau khi ngu).
- **So sanh trung thuc voi phuong an goi API:** neu duoc hoi "vay sao khong
  dung ca 2", tra loi: chatbot API (GPT-4o-mini) on dinh hon, khong ton phi
  ha tang, phu hop lam tinh nang chinh thuc; model tu train la minh chung
  nhom co kha nang tu fine-tune mot LLM thuc su, co the dung song song hoac
  thay the tuy ngu canh (kien truc pluggable qua `app.ai.provider`).
