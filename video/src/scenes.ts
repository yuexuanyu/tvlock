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
    "img": "scene2",
    "label": "电视端",
    "orient": "land",
    "title": "孩子一看动画\n就停不下来。",
    "kicker": "这事儿，你管得住吗？",
    "bullets": [],
    "audio": "audio/n01.mp3",
    "dur": 5.508,
    "durFrames": 165,
    "line": "孩子一看动画就停不下来。这事儿，你管得住吗？"
  },
  {
    "kind": "devices",
    "devFrames": [
      {
        "img": "scene2",
        "label": "电视",
        "orient": "land"
      },
      {
        "img": "p_quiz",
        "label": "手机",
        "orient": "port"
      }
    ],
    "title": "它叫知守",
    "kicker": "电视上装一个，手机上装一个",
    "bullets": [
      "同一套规矩，两块屏一起管",
      "装完不用天天盯着，自己会跑"
    ],
    "audio": "audio/n02.mp3",
    "dur": 6.564,
    "durFrames": 197,
    "line": "我们做了个工具，叫知守。电视上装一个，手机上装一个。"
  },
  {
    "kind": "feature",
    "img": "scene1",
    "label": "电视端 · 答题页",
    "orient": "land",
    "title": "到点，画面自己停下",
    "kicker": "不是锁屏，是出一道题",
    "bullets": [
      "看够时间，先答一道题",
      "答不上来，就继续看不了"
    ],
    "audio": "audio/n03.mp3",
    "dur": 7.02,
    "durFrames": 211,
    "line": "它不是锁屏。看到设定的时间，画面自己停下来，先答一道题。"
  },
  {
    "kind": "feature",
    "img": "p_pin",
    "label": "手机端 · 口令页",
    "orient": "port",
    "title": "口令每分钟变一次",
    "kicker": "答案就在时间里",
    "bullets": [
      "屏幕上只显示当前时间 HH:mm",
      "没有算法提示，孩子猜不到"
    ],
    "audio": "audio/n04.mp3",
    "dur": 8.268,
    "durFrames": 248,
    "line": "答案就在时间里。口令每分钟变一次，屏幕上只显示当前时间，孩子猜不到。"
  },
  {
    "kind": "feature",
    "img": "scene4",
    "label": "电视端 · 锁定态",
    "orient": "land",
    "title": "猜错一次，\n锁十分钟",
    "kicker": "只有一次机会",
    "bullets": [
      "改手机时间也没用，它认网络时间",
      "锁定时长 = 家长设的观看时长"
    ],
    "audio": "audio/n05.mp3",
    "dur": 7.404,
    "durFrames": 222,
    "line": "猜错一次，直接锁十分钟。改手机时间也没用，它认的是网络时间。"
  },
  {
    "kind": "feature",
    "img": "p_rest",
    "label": "手机端 · 休息页",
    "orient": "port",
    "title": "看久了，强制休息",
    "kicker": "不是提醒，是强制",
    "bullets": [
      "抬头、看远处、数到二十",
      "休息多久，家长自己调"
    ],
    "audio": "audio/n06.mp3",
    "dur": 7.644,
    "durFrames": 229,
    "line": "看久了还会强制休息。抬头，看远处，数到二十，让眼睛缓一缓。"
  },
  {
    "kind": "feature",
    "img": "p_stats",
    "label": "手机端 · 家长模式",
    "orient": "port",
    "title": "规则你定",
    "kicker": "孩子那边看不到这些",
    "bullets": [
      "多久弹一次题、答对几道才放行",
      "今天看了多久、答了几轮，一目了然"
    ],
    "audio": "audio/n07.mp3",
    "dur": 7.26,
    "durFrames": 218,
    "line": "规则你定：多久弹一次题，答对几道才放行。孩子那边看不到这些。"
  },
  {
    "kind": "feature",
    "img": "scene7",
    "label": "电视端 · 家长设置",
    "orient": "land",
    "title": "游戏不打断",
    "kicker": "不破坏游戏体验",
    "bullets": [
      "时间和题数在后台攒着",
      "退出游戏，一次答完"
    ],
    "audio": "audio/n08.mp3",
    "dur": 7.404,
    "durFrames": 222,
    "line": "游戏不打断。时间和题数都在后台攒着，退出游戏，一次答完。"
  },
  {
    "kind": "brand",
    "img": "scene8",
    "orient": "land",
    "title": "知守",
    "kicker": "用知识守护孩子",
    "bullets": [],
    "audio": "audio/n09.mp3",
    "dur": 3.588,
    "durFrames": 108,
    "line": "知守，用知识守护孩子。"
  }
];

export const TOTAL_FRAMES = SLIDES.reduce((s, x) => s + x.durFrames, 0);
