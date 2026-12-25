# -*- coding: utf-8 -*-
"""Chuyển giản thể → phồn thể (Đài Loan) bằng bảng ký tự tự lập + một số cụm từ khác biệt vùng miền.
Không có OpenCC trong môi trường (mạng bị chặn) nên chỉ phủ các ký tự thực sự xuất hiện trong chuỗi giao diện."""
PHRASES = [
    ("读屏助手", "螢幕報讀"), ("自定义", "自訂"), ("设备", "裝置"), ("后台", "背景"), ("基于", "基於"), ("通过", "透過"),
    ("无障碍", "無障礙"), ("屏幕", "螢幕"), ("快捷设置", "快速設定"), ("默认设置", "預設設定"), ("默认", "預設"),
    ("设置", "設定"), ("通知栏", "通知欄"), ("应用语言", "應用程式語言"), ("应用", "應用程式"), ("脚本", "指令碼"),
    ("插件", "外掛程式"), ("菜单", "選單"), ("网络", "網路"), ("剪贴板", "剪貼簿"), ("复制", "複製"),
    ("恢复", "恢復"), ("重复", "重複"), ("粘贴", "貼上"), ("剪切", "剪下"), ("标签", "標籤"), ("振动", "震動"),
    ("触摸", "觸控"), ("打开", "開啟"), ("文件", "檔案"), ("信息", "資訊"), ("朗读", "朗讀"), ("存储", "儲存空間"),
    ("光标", "游標"), ("日志", "日誌"), ("视频", "影片"), ("支持", "支援"), ("软件", "軟體"), ("服务", "服務"),
    ("剩余", "剩餘"), ("丢", "丟"), ("决", "決"),
    ("云端", "雲端"), ("密钥", "金鑰"), ("日历", "日曆"), ("堆栈", "堆疊"), ("制表", "製表"),
]
_SIMPLE = "与专个为义仅从优会体备复处头夹导将层属带帮广应开强录当态执扩护报择换据无时术机权条标栏欢没测滚点状独现电码碍称稳签简类级细经结绘给络统继续编缘网脚节获装见规触认让讯记许设访识词译试该语误说请读调败贴转轻载较辑输辞边达过运还这进迟适选里钮银链销错长闭问间页顶项顺须题额风馈麦务动势区单双发号后听启响图块声实审尔尽并联创删别则刚关冲击储内对导刷两约来乐于减变暂样环连阅随键数话详盘写隐终断检远显验证诊尝绝浏览组溃畅滤静弹围计总洁盖确离种范车叠划准"
_TRAD = "與專個為義僅從優會體備復處頭夾導將層屬帶幫廣應開強錄當態執擴護報擇換據無時術機權條標欄歡沒測滾點狀獨現電碼礙稱穩簽簡類級細經結繪給絡統繼續編緣網腳節獲裝見規觸認讓訊記許設訪識詞譯試該語誤說請讀調敗貼轉輕載較輯輸辭邊達過運還這進遲適選裡鈕銀鏈銷錯長閉問間頁頂項順須題額風饋麥務動勢區單雙發號後聽啟響圖塊聲實審爾盡並聯創刪別則剛關衝擊儲內對導刷兩約來樂於減變暫樣環連閱隨鍵數話詳盤寫隱終斷檢遠顯驗證診嘗絕瀏覽組潰暢濾靜彈圍計總潔蓋確離種範車疊劃準"
# zip sẽ cắt ngầm nếu hai chuỗi lệch độ dài, nên kiểm tra rõ ràng ở đây.
assert len(_SIMPLE) == len(_TRAD), "bảng ký tự giản/phồn lệch độ dài"
CHARS = dict(zip(_SIMPLE, _TRAD))
# Bổ sung (2.36.0): ký tự còn sót ở các chuỗi cũ (无线, 离线, 就绪, 响铃, 云端...). Cặp đã kiểm độ dài bằng assert ngay dưới.
_SIMPLE2, _TRAD2 = "线绪钥铃云", "線緒鑰鈴雲"
assert len(_SIMPLE2) == len(_TRAD2)
CHARS.update(zip(_SIMPLE2, _TRAD2))
# Bổ sung (2.37.0): rà bằng OpenCC (chỉ dùng để kiểm tra, không đóng gói) thấy còn sót các ký tự giản thể dưới đây trong
# bản zh-Hant (màu sắc, camera, cuộc gọi, khóa màn hình...). Chọn dạng dùng ở Đài Loan: 账 -> 帳 (帳號, 帳戶), không phải 賬.
_SIMPLE3 = "余况扰询纬颜挂锁补释书侧张倾画红黄绿蓝浅吗摄产费扫维邮荐账"
_TRAD3 = "餘況擾詢緯顏掛鎖補釋書側張傾畫紅黃綠藍淺嗎攝產費掃維郵薦帳"
assert len(_SIMPLE3) == len(_TRAD3), "bảng ký tự giản/phồn (bổ sung 2.37.0) lệch độ dài"
CHARS.update(zip(_SIMPLE3, _TRAD3))
# Bổ sung (2.38.0): 旧, 着 (Đài Loan viết 著), 栈 còn sót dạng giản thể.
_SIMPLE4, _TRAD4 = "旧着栈", "舊著棧"
assert len(_SIMPLE4) == len(_TRAD4), "bảng ký tự giản/phồn (bổ sung 2.38.0) lệch độ dài"
CHARS.update(zip(_SIMPLE4, _TRAD4))
def to_trad(s):
    for a, b in PHRASES:
        s = s.replace(a, b)
    return "".join(CHARS.get(c, c) for c in s)
