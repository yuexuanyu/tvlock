export type Orient = 'land' | 'port';
export type Slide = {
  kind: 'statement' | 'devices' | 'feature' | 'brand';
  title: string; kicker: string; bullets: string[];
  img?: string; label?: string; orient?: Orient;
  devFrames?: {img: string; label: string; orient?: Orient}[];
  audio: string; dur: number; durFrames: number; line: string;
};

export const FPS = 30;

export const SLIDES: Slide[] = [
  {
    "kind": "statement",
    "img": "q_board",
    "label": "门店 · 数据大屏",
    "orient": "land",
    "title": "练了三年，\n记录还在群里。",
    "kicker": "散在群里、纸上、脑子里",
    "bullets": [],
    "audio": "audio/q01.mp3",
    "dur": 6.588,
    "durFrames": 198,
    "line": "练了三年，你的训练记录还散在微信群、纸质本子和脑子里。"
  },
  {
    "kind": "devices",
    "devFrames": [
      {
        "img": "q_board",
        "label": "门店大屏",
        "orient": "land"
      },
      {
        "img": "q_mobile",
        "label": "会员手机",
        "orient": "port"
      }
    ],
    "title": "它叫轻记",
    "kicker": "一块屏，一条曲线",
    "bullets": [
      "同一份记录，两端都在看",
      "装完不用改会员的训练习惯"
    ],
    "audio": "audio/q02.mp3",
    "dur": 6.924,
    "durFrames": 208,
    "line": "我们做了个东西，叫轻记。健身房里一块屏，手机上一条曲线。"
  },
  {
    "kind": "feature",
    "img": "q_lib",
    "label": "门店 · 动作库与训练记录",
    "orient": "land",
    "title": "摄像头自己认",
    "kicker": "不用戴表，也不用自己记",
    "bullets": [
      "三十个动作，谁在练什么自动对上",
      "组数、次数、重量都在后台攒着"
    ],
    "audio": "audio/q03.mp3",
    "dur": 8.556,
    "durFrames": 257,
    "line": "不用戴手表，也不用自己记。摄像头认得出是谁，做了几组、几次、多重。"
  },
  {
    "kind": "feature",
    "img": "q_calib",
    "label": "门店 · 机位标定",
    "orient": "land",
    "title": "两个机位，\n先对齐",
    "kicker": "装好一次，之后不用管",
    "bullets": [
      "标定一次，人一进画面就认出来",
      "识别结果回读到训练记录"
    ],
    "audio": "audio/q04.mp3",
    "dur": 6.156,
    "durFrames": 185,
    "line": "两个机位一对上，谁在练什么、做了几个，全部自动对齐。"
  },
  {
    "kind": "feature",
    "img": "q_mobile",
    "label": "会员手机 · 训练曲线",
    "orient": "port",
    "title": "进步看得见",
    "kicker": "本期、上期、去年同期同屏",
    "bullets": [
      "今天练了什么，一屏看完",
      "比上个月强多少，曲线自己说"
    ],
    "audio": "audio/q05.mp3",
    "dur": 6.54,
    "durFrames": 196,
    "line": "练完打开手机，今天练了什么，比上个月强多少，全在曲线上。"
  },
  {
    "kind": "feature",
    "img": "q_index",
    "label": "身体档案 · 演示档案",
    "orient": "land",
    "title": "档案跟着人走",
    "kicker": "六个来源汇成一个人的数据",
    "bullets": [
      "3,877 条指标、916 天，翻得出来",
      "Demo 数据，可导出可删除"
    ],
    "audio": "audio/q06.mp3",
    "dur": 8.508,
    "durFrames": 255,
    "line": "一个人身上的数据汇成一份档案：六个来源，三千八百七十七条指标，九百一十六天。"
  },
  {
    "kind": "feature",
    "img": "q_record",
    "label": "录入 · 语音填表",
    "orient": "land",
    "title": "说一句就记一条",
    "kicker": "不想打字就不用打字",
    "bullets": [
      "说「今天深蹲 80 公斤 4 组」自动填好",
      "也可以拍照、手填、导入"
    ],
    "audio": "audio/q07.mp3",
    "dur": 5.748,
    "durFrames": 172,
    "line": "不想打字就说话。说一句，系统自己把表填好。"
  },
  {
    "kind": "feature",
    "img": "q_import",
    "label": "导入中心 · 多格式",
    "orient": "land",
    "title": "什么数据都能进",
    "kicker": "手环、体测仪、体检报告",
    "bullets": [
      "CSV、Excel、JSON、Apple 健康",
      "照片也能 OCR 认出来"
    ],
    "audio": "audio/q08.mp3",
    "dur": 5.676,
    "durFrames": 170,
    "line": "手环、体测仪、体检报告，什么格式都能导进来。"
  },
  {
    "kind": "brand",
    "img": "q_board",
    "orient": "land",
    "title": "轻记",
    "kicker": "把训练记成一辈子的数据",
    "bullets": [],
    "audio": "audio/q09.mp3",
    "dur": 4.188,
    "durFrames": 126,
    "line": "轻记，把训练记成一辈子的数据。"
  }
];

export const TOTAL_FRAMES = SLIDES.reduce((s, x) => s + x.durFrames, 0);
