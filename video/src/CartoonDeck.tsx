import React from 'react';
import {
  AbsoluteFill,
  Audio,
  Img,
  Sequence,
  interpolate,
  spring,
  staticFile,
  useCurrentFrame,
  useVideoConfig,
} from 'remotion';
import type {SlideData} from './Deck';

/* 卡通版配色：奶油底 + 粗描边 + 贴纸阴影 */
const CREAM = '#FFF4E4';
const INK = '#2A2A33';
const ORANGE = '#FF7A3D';
const BLUE = '#2F8FE0';
const GREEN = '#35B37E';
const YELLOW = '#FFC93C';
const FONT = '"PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", sans-serif';

const pop = (frame: number, fps: number, delay: number, damp = 12) =>
  spring({frame: frame - delay, fps, config: {damping: damp, mass: 0.6, stiffness: 130}});

const usePop = (delay: number) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const s = pop(frame, fps, delay);
  return {opacity: Math.min(1, s * 1.15), transform: `scale(${0.86 + 0.14 * s}) translateY(${(1 - s) * 18}px)`};
};

/* ------------------------------------------------------------ 背景：奶油纸 + 圆点 */
const Paper: React.FC = () => {
  const f = useCurrentFrame();
  const drift = Math.sin(f / 90) * 8;
  return (
    <AbsoluteFill style={{backgroundColor: CREAM}}>
      <AbsoluteFill
        style={{
          backgroundImage: `radial-gradient(${'#E9D7BB'} 3px, transparent 3px)`,
          backgroundSize: '54px 54px',
          backgroundPosition: `${drift}px ${drift}px`,
          opacity: 0.75,
        }}
      />
      <AbsoluteFill
        style={{
          background:
            `radial-gradient(720px 520px at 12% 8%, rgba(255,201,60,0.35) 0%, rgba(255,201,60,0) 62%),` +
            `radial-gradient(680px 520px at 90% 92%, rgba(47,143,224,0.22) 0%, rgba(47,143,224,0) 62%)`,
        }}
      />
    </AbsoluteFill>
  );
};

/* ------------------------------------------------------------ 贴纸 + 截图卡 */
const Sticker: React.FC<{
  img: string;
  dir: string;
  label?: string;
  width: number;
  rotate?: number;
  delay?: number;
  tape?: boolean;
}> = ({img, dir, label, width, rotate = -2.5, delay = 8, tape = true}) => {
  const p = usePop(delay);
  return (
    <div style={{position: 'relative', ...p}}>
      <div
        style={{
          width,
          padding: 12,
          borderRadius: 22,
          background: '#FFFFFF',
          border: `5px solid ${INK}`,
          boxShadow: '10px 12px 0 rgba(42,42,51,0.16)',
          transform: `rotate(${rotate}deg)`,
        }}
      >
        <div style={{borderRadius: 12, overflow: 'hidden', background: '#0A0E15', display: 'flex'}}>
          <Img
            src={staticFile(`${dir}/${img}.jpg`)}
            style={{width: '100%', height: 'auto', display: 'block'}}
          />
        </div>
        {label ? (
          <div
            style={{
              marginTop: 10,
              textAlign: 'center',
              fontFamily: FONT,
              fontSize: 24,
              fontWeight: 700,
              letterSpacing: 1,
              color: INK,
            }}
          >
            {label}
          </div>
        ) : null}
      </div>
      {tape ? (
        <div
          style={{
            position: 'absolute',
            top: -18,
            left: '50%',
            width: 130,
            height: 34,
            marginLeft: -65,
            background: 'rgba(255,201,60,0.85)',
            border: `3px solid ${INK}`,
            borderRadius: 6,
            transform: 'rotate(-4deg)',
          }}
        />
      ) : null}
    </div>
  );
};

/* ------------------------------------------------------------ 卡通图标 */
const IconTV: React.FC<{size?: number; screenImg?: string; dir?: string}> = ({
  size = 300,
  screenImg,
  dir = 'img',
}) => (
  <svg width={size} height={size * 0.78} viewBox="0 0 200 156">
    <line x1="78" y1="26" x2="62" y2="6" stroke={INK} strokeWidth="6" strokeLinecap="round" />
    <line x1="122" y1="26" x2="138" y2="6" stroke={INK} strokeWidth="6" strokeLinecap="round" />
    <circle cx="62" cy="6" r="6" fill={ORANGE} stroke={INK} strokeWidth="3" />
    <circle cx="138" cy="6" r="6" fill={BLUE} stroke={INK} strokeWidth="3" />
    <rect x="10" y="26" width="180" height="112" rx="16" fill="#FFFFFF" stroke={INK} strokeWidth="6" />
    <rect x="24" y="40" width="152" height="84" rx="9" fill="#DCEBFA" stroke={INK} strokeWidth="4" />
    {screenImg ? (
      <foreignObject x="24" y="40" width="152" height="84">
        <Img
          src={staticFile(`${dir}/${screenImg}.jpg`)}
          style={{width: '100%', height: '100%', objectFit: 'cover', borderRadius: 9}}
        />
      </foreignObject>
    ) : (
      <>
        <circle cx="100" cy="82" r="26" fill={YELLOW} stroke={INK} strokeWidth="4" />
        <line x1="100" y1="82" x2="100" y2="66" stroke={INK} strokeWidth="4" strokeLinecap="round" />
        <line x1="100" y1="82" x2="113" y2="88" stroke={INK} strokeWidth="4" strokeLinecap="round" />
      </>
    )}
    <line x1="66" y1="138" x2="60" y2="150" stroke={INK} strokeWidth="6" strokeLinecap="round" />
    <line x1="134" y1="138" x2="140" y2="150" stroke={INK} strokeWidth="6" strokeLinecap="round" />
  </svg>
);

const IconPhone: React.FC<{size?: number; screenImg?: string; dir?: string}> = ({
  size = 170,
  screenImg,
  dir = 'img_phone',
}) => (
  <svg width={size} height={size * 1.87} viewBox="0 0 92 172">
    <rect x="4" y="4" width="84" height="164" rx="17" fill="#FFFFFF" stroke={INK} strokeWidth="6" />
    <rect x="13" y="20" width="66" height="132" rx="7" fill="#F3F7FF" stroke={INK} strokeWidth="3" />
    {screenImg ? (
      <foreignObject x="13" y="20" width="66" height="132">
        <Img
          src={staticFile(`${dir}/${screenImg}.jpg`)}
          style={{width: '100%', height: '100%', objectFit: 'cover', objectPosition: 'top'}}
        />
      </foreignObject>
    ) : (
      <text x="46" y="96" textAnchor="middle" fontFamily={FONT} fontSize="30" fontWeight="700" fill={INK}>
        11:00
      </text>
    )}
    <circle cx="46" cy="160" r="4" fill={INK} />
  </svg>
);

const Mascot: React.FC<{size?: number; mood?: 'happy' | 'shy'}> = ({size = 300, mood = 'happy'}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const bob = Math.sin((frame / fps) * 2.2) * 8;
  return (
    <svg width={size} height={size} viewBox="0 0 200 200" style={{transform: `translateY(${bob}px)`}}>
      {/* 身体：盾牌形（知守） */}
      <path
        d="M100 16 C138 30 158 38 158 62 L158 108 C158 146 128 172 100 186 C72 172 42 146 42 108 L42 62 C42 38 62 30 100 16 Z"
        fill={BLUE}
        stroke={INK}
        strokeWidth="7"
        strokeLinejoin="round"
      />
      <path
        d="M100 38 C126 48 138 54 138 70 L138 106 C138 134 118 152 100 162 C82 152 62 134 62 106 L62 70 C62 54 74 48 100 38 Z"
        fill="#FFFFFF"
        stroke={INK}
        strokeWidth="5"
        strokeLinejoin="round"
      />
      {/* 眼睛 */}
      <circle cx="82" cy="92" r="9" fill={INK} />
      <circle cx="118" cy="92" r="9" fill={INK} />
      <circle cx="85" cy="88" r="3" fill="#FFFFFF" />
      <circle cx="121" cy="88" r="3" fill="#FFFFFF" />
      {/* 嘴 */}
      {mood === 'happy' ? (
        <path d="M84 112 Q100 130 116 112" stroke={INK} strokeWidth="6" fill="none" strokeLinecap="round" />
      ) : (
        <line x1="86" y1="116" x2="114" y2="116" stroke={INK} strokeWidth="6" strokeLinecap="round" />
      )}
      {/* 腮红 */}
      <circle cx="72" cy="110" r="7" fill={ORANGE} opacity="0.55" />
      <circle cx="128" cy="110" r="7" fill={ORANGE} opacity="0.55" />
    </svg>
  );
};

const CheckBullet: React.FC<{text: string; delay: number}> = ({text, delay}) => {
  const p = usePop(delay);
  return (
    <div style={{display: 'flex', alignItems: 'flex-start', gap: 16, ...p}}>
      <svg width="34" height="34" viewBox="0 0 34 34" style={{marginTop: 4, flexShrink: 0}}>
        <circle cx="17" cy="17" r="15" fill={GREEN} stroke={INK} strokeWidth="4" />
        <path d="M10 17 L15 22 L24 12" stroke="#FFFFFF" strokeWidth="5" fill="none" strokeLinecap="round" strokeLinejoin="round" />
      </svg>
      <div style={{fontFamily: FONT, fontSize: 32, lineHeight: 1.45, fontWeight: 600, color: INK}}>{text}</div>
    </div>
  );
};

const Headline: React.FC<{kicker?: string; title: string; size?: number; delay?: number}> = ({
  kicker,
  title,
  size = 86,
  delay = 4,
}) => {
  const p = usePop(delay);
  return (
    <div style={{...p}}>
      {kicker ? (
        <div
          style={{
            display: 'inline-block',
            padding: '8px 20px',
            marginBottom: 22,
            borderRadius: 999,
            background: YELLOW,
            border: `4px solid ${INK}`,
            fontFamily: FONT,
            fontSize: 28,
            fontWeight: 700,
            letterSpacing: 1,
            color: INK,
            boxShadow: '5px 6px 0 rgba(42,42,51,0.16)',
          }}
        >
          {kicker}
        </div>
      ) : null}
      <div
        style={{
          fontFamily: FONT,
          fontSize: size,
          fontWeight: 800,
          lineHeight: 1.2,
          letterSpacing: 1,
          color: INK,
          whiteSpace: 'pre-line',
        }}
      >
        {title}
      </div>
    </div>
  );
};

/* ------------------------------------------------------------ 版式 */
const Statement: React.FC<{s: SlideData; dir: string; dirP: string}> = ({s, dir}) => (
  <AbsoluteFill>
    <Paper />
    <div style={{position: 'absolute', left: 110, top: 300, width: 900}}>
      <Headline kicker={s.kicker} title={s.title} size={104} delay={2} />
    </div>
    <div style={{position: 'absolute', left: 150, bottom: 40}}>
      <Mascot size={320} mood="shy" />
    </div>
    <div style={{position: 'absolute', right: 96, top: 318}}>
      <Sticker img={s.img!} dir={dir} width={620} rotate={-3} delay={10} />
    </div>
  </AbsoluteFill>
);

const Devices: React.FC<{s: SlideData; dir: string; dirP: string}> = ({s, dir, dirP}) => {
  const tv = s.devFrames?.[0];
  const ph = s.devFrames?.[1];
  const p1 = usePop(10);
  const p2 = usePop(16);
  return (
    <AbsoluteFill>
      <Paper />
      <div style={{position: 'absolute', left: 0, right: 0, top: 118, display: 'flex', flexDirection: 'column', alignItems: 'center'}}>
        <Headline kicker={s.kicker} title={s.title} size={92} delay={2} />
      </div>
      <div style={{position: 'absolute', left: 0, right: 0, top: 420, display: 'flex', justifyContent: 'center', alignItems: 'flex-end', gap: 90}}>
        <div style={{...p1, display: 'flex', flexDirection: 'column', alignItems: 'center'}}>
          <IconTV size={520} screenImg={tv?.img} dir={dir} />
          <Chip text={tv?.label ?? '电视'} color={ORANGE} />
        </div>
        <div style={{...p2, display: 'flex', flexDirection: 'column', alignItems: 'center'}}>
          <IconPhone size={230} screenImg={ph?.img} dir={dirP} />
          <Chip text={ph?.label ?? '手机'} color={BLUE} />
        </div>
      </div>
      <div style={{position: 'absolute', left: 0, right: 0, bottom: 76, display: 'flex', justifyContent: 'center', gap: 56}}>
        {s.bullets.map((b, i) => (
          <CheckBullet key={b} text={b} delay={22 + i * 5} />
        ))}
      </div>
    </AbsoluteFill>
  );
};

const Chip: React.FC<{text: string; color: string}> = ({text, color}) => (
  <div
    style={{
      marginTop: 14,
      padding: '6px 22px',
      borderRadius: 999,
      background: color,
      border: `4px solid ${INK}`,
      fontFamily: FONT,
      fontSize: 26,
      fontWeight: 800,
      color: '#FFFFFF',
      letterSpacing: 1,
      boxShadow: '4px 5px 0 rgba(42,42,51,0.16)',
    }}
  >
    {text}
  </div>
);

const Feature: React.FC<{s: SlideData; dir: string; dirP: string; index: number}> = ({s, dir, dirP, index}) => {
  const isPort = s.orient === 'port';
  return (
    <AbsoluteFill>
      <Paper />
      {/* 序号 */}
      <div
        style={{
          position: 'absolute',
          left: 96,
          top: 96,
          fontFamily: FONT,
          fontSize: 150,
          fontWeight: 800,
          color: ORANGE,
          opacity: 0.28,
          letterSpacing: -4,
        }}
      >
        {String(index + 1).padStart(2, '0')}
      </div>
      <div style={{position: 'absolute', left: 110, top: 268, width: isPort ? 760 : 660}}>
        <Headline kicker={s.kicker} title={s.title} size={isPort ? 78 : 72} delay={2} />
        <div style={{display: 'flex', flexDirection: 'column', gap: 20, marginTop: 40}}>
          {s.bullets.map((b, i) => (
            <CheckBullet key={b} text={b} delay={12 + i * 5} />
          ))}
        </div>
      </div>
      <div style={{position: 'absolute', right: isPort ? 240 : 90, top: isPort ? 120 : 250}}>
        <Sticker
          img={s.img!}
          dir={isPort ? dirP : dir}
          width={isPort ? 430 : 860}
          rotate={isPort ? 2.5 : -1.8}
          delay={8}
        />
      </div>
    </AbsoluteFill>
  );
};

const Brand: React.FC<{s: SlideData; dir: string; brand: string}> = ({s, brand}) => {
  const p1 = usePop(4);
  const p2 = usePop(14);
  const p3 = usePop(24);
  return (
    <AbsoluteFill>
      <Paper />
      <AbsoluteFill style={{justifyContent: 'center', alignItems: 'center'}}>
        <div style={{...p1}}>
          <Mascot size={280} />
        </div>
        <div
          style={{
            fontFamily: FONT,
            fontSize: 170,
            fontWeight: 800,
            letterSpacing: 18,
            color: INK,
            marginTop: 10,
            ...p2,
          }}
        >
          {brand}
        </div>
        <div
          style={{
            marginTop: 10,
            padding: '10px 30px',
            borderRadius: 999,
            background: ORANGE,
            border: `5px solid ${INK}`,
            fontFamily: FONT,
            fontSize: 42,
            fontWeight: 800,
            color: '#FFFFFF',
            letterSpacing: 4,
            boxShadow: '6px 7px 0 rgba(42,42,51,0.18)',
            ...p3,
          }}
        >
          {s.kicker}
        </div>
      </AbsoluteFill>
    </AbsoluteFill>
  );
};

/* ------------------------------------------------------------ 主组件 */
export const CartoonDeck: React.FC<{
  slides: SlideData[];
  brand: string;
  imgDir: string;
  imgPhoneDir: string;
}> = ({slides, brand, imgDir, imgPhoneDir}) => {
  let cursor = 0;
  return (
    <AbsoluteFill style={{backgroundColor: CREAM}}>
      {slides.map((s, i) => {
        const from = cursor;
        cursor += s.durFrames;
        return (
          <Sequence key={i} from={from} durationInFrames={s.durFrames}>
            {s.kind === 'statement' ? (
              <Statement s={s} dir={imgDir} dirP={imgPhoneDir} />
            ) : s.kind === 'devices' ? (
              <Devices s={s} dir={imgDir} dirP={imgPhoneDir} />
            ) : s.kind === 'brand' ? (
              <Brand s={s} dir={imgDir} brand={brand} />
            ) : (
              <Feature s={s} dir={imgDir} dirP={imgPhoneDir} index={i} />
            )}
            <Audio src={staticFile(s.audio)} />
          </Sequence>
        );
      })}
    </AbsoluteFill>
  );
};
