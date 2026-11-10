import React from 'react';
import {
  AbsoluteFill,
  Audio,
  Easing,
  Img,
  Sequence,
  interpolate,
  spring,
  staticFile,
  useCurrentFrame,
  useVideoConfig,
} from 'remotion';

export type Orient = 'land' | 'port';

export type SlideData = {
  kind: 'statement' | 'devices' | 'feature' | 'brand';
  title: string;
  kicker: string;
  bullets: string[];
  img?: string;
  label?: string;
  orient?: Orient;
  devFrames?: {img: string; label: string; orient?: Orient}[];
  audio: string;
  dur: number;
  durFrames: number;
  line: string;
};

const FONT = '"PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", sans-serif';

const hexToRgba = (hex: string, a: number) => {
  const h = hex.replace('#', '');
  const r = parseInt(h.slice(0, 2), 16);
  const g = parseInt(h.slice(2, 4), 16);
  const b = parseInt(h.slice(4, 6), 16);
  return `rgba(${r},${g},${b},${a})`;
};

/* ---------------------------------------------------------------- 动效原语 */
const useEnter = (delay: number) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const s = spring({frame: frame - delay, fps, config: {damping: 200, mass: 0.7, stiffness: 110}});
  return {opacity: s, transform: `translateY(${(1 - s) * 26}px)`};
};

/* ---------------------------------------------------------------- 背景 */
const Backdrop: React.FC<{img?: string; dir: string; blur?: number; dim?: number}> = ({
  img,
  dir,
  blur = 26,
  dim = 0.86,
}) => {
  const f = useCurrentFrame();
  const drift = Math.sin(f / 130) * 40;
  return (
    <AbsoluteFill style={{backgroundColor: '#060A14'}}>
      {img ? (
        <AbsoluteFill>
          <Img
            src={staticFile(`${dir}/${img}.jpg`)}
            style={{
              width: '100%',
              height: '100%',
              objectFit: 'cover',
              filter: `blur(${blur}px) saturate(1.05)`,
              transform: 'scale(1.12)',
              opacity: 1 - dim,
            }}
          />
        </AbsoluteFill>
      ) : null}
      <AbsoluteFill
        style={{
          background: 'linear-gradient(135deg, #070C18 0%, #0C1526 46%, #060A14 100%)',
          opacity: 0.94,
        }}
      />
      <AbsoluteFill
        style={{
          background:
            `radial-gradient(900px 620px at ${12 + drift / 20}% 6%, rgba(47,107,224,0.22) 0%, rgba(47,107,224,0) 62%),` +
            `radial-gradient(760px 560px at ${92 - drift / 24}% 96%, rgba(24,64,140,0.20) 0%, rgba(24,64,140,0) 60%)`,
        }}
      />
      <AbsoluteFill
        style={{
          backgroundImage:
            'linear-gradient(rgba(255,255,255,0.045) 1px, transparent 1px),' +
            'linear-gradient(90deg, rgba(255,255,255,0.045) 1px, transparent 1px)',
          backgroundSize: '96px 96px',
          opacity: 0.35,
          maskImage: 'radial-gradient(circle at 50% 46%, rgba(0,0,0,0.9) 0%, rgba(0,0,0,0.15) 78%)',
          WebkitMaskImage:
            'radial-gradient(circle at 50% 46%, rgba(0,0,0,0.9) 0%, rgba(0,0,0,0.15) 78%)',
        }}
      />
    </AbsoluteFill>
  );
};

/* ---------------------------------------------------------------- 截图卡片 */
const Shot: React.FC<{
  img: string;
  dir: string;
  label?: string;
  width: number;
  orient?: Orient;
  delay?: number;
  accent: string;
}> = ({img, dir, label, width, orient = 'land', delay = 8, accent}) => {
  const a = useEnter(delay);
  const h = Math.round(orient === 'port' ? (width * 16) / 9 : (width * 9) / 16);

  return (
    <div style={{display: 'flex', flexDirection: 'column', alignItems: 'center', ...a}}>
      {label ? (
        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: 10,
            marginBottom: 16,
            padding: '8px 18px',
            borderRadius: 999,
            background: hexToRgba(accent, 0.14),
            border: `1px solid ${hexToRgba(accent, 0.38)}`,
          }}
        >
          <div style={{width: 7, height: 7, borderRadius: 4, background: accent}} />
          <div
            style={{
              fontFamily: FONT,
              fontSize: 21,
              letterSpacing: 1.5,
              color: 'rgba(200,218,248,0.96)',
            }}
          >
            {label}
          </div>
        </div>
      ) : null}

      {/* 卡片：外框 + 内衬 + 不裁切不缩放的原图 */}
      <div
        style={{
          width,
          height: h,
          borderRadius: 20,
          padding: 16,
          background: 'linear-gradient(180deg, rgba(255,255,255,0.10) 0%, rgba(255,255,255,0.03) 100%)',
          boxShadow: `0 34px 80px rgba(0,0,0,0.62), 0 4px 16px rgba(0,0,0,0.44), 0 0 0 1px rgba(255,255,255,0.16), 0 0 0 3px ${hexToRgba(
            accent,
            0.16
          )}`,
        }}
      >
        <div
          style={{
            width: '100%',
            height: '100%',
            borderRadius: 13,
            overflow: 'hidden',
            background: '#070A11',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            boxShadow: 'inset 0 0 0 1px rgba(255,255,255,0.06)',
          }}
        >
          <Img
            src={staticFile(`${dir}/${img}.jpg`)}
            style={{
              maxWidth: '100%',
              maxHeight: '100%',
              objectFit: 'contain',
              display: 'block',
            }}
          />
        </div>
      </div>
    </div>
  );
};

/* ---------------------------------------------------------------- 页面装饰 */
const Chrome: React.FC<{index: number; total: number; brand: string; accent: string}> = ({
  index,
  total,
  brand,
  accent,
}) => {
  const a = useEnter(2);
  return (
    <>
      <div style={{position: 'absolute', left: 96, top: 62, display: 'flex', alignItems: 'center', gap: 12, ...a}}>
        <div style={{width: 10, height: 10, borderRadius: 5, background: accent}} />
        <div style={{fontFamily: FONT, fontSize: 26, fontWeight: 600, letterSpacing: 8, color: 'rgba(255,255,255,0.92)'}}>
          {brand}
        </div>
      </div>
      <div style={{position: 'absolute', right: 96, top: 70, display: 'flex', alignItems: 'center', gap: 10, ...a}}>
        {Array.from({length: total}).map((_, i) => (
          <div
            key={i}
            style={{
              width: i === index ? 34 : 10,
              height: 10,
              borderRadius: 5,
              background: i === index ? accent : 'rgba(255,255,255,0.22)',
            }}
          />
        ))}
      </div>
      <div
        style={{
          position: 'absolute',
          right: 96,
          bottom: 58,
          fontFamily: FONT,
          fontSize: 22,
          letterSpacing: 4,
          color: 'rgba(160,180,210,0.62)',
          ...a,
        }}
      >
        {String(index + 1).padStart(2, '0')} / {String(total).padStart(2, '0')}
      </div>
    </>
  );
};

/* ---------------------------------------------------------------- 文字块 */
const Kicker: React.FC<{text: string; accent: string; delay?: number}> = ({text, accent, delay = 0}) => {
  const a = useEnter(delay);
  return (
    <div style={{display: 'flex', alignItems: 'center', gap: 14, ...a}}>
      <div style={{width: 46, height: 2, background: accent, opacity: 0.9}} />
      <div style={{fontFamily: FONT, fontSize: 26, letterSpacing: 2, color: hexToRgba(accent, 0.95), fontWeight: 500}}>
        {text}
      </div>
    </div>
  );
};

const Title: React.FC<{text: string; size?: number; delay?: number}> = ({text, size = 72, delay = 4}) => {
  const a = useEnter(delay);
  return (
    <div
      style={{
        fontFamily: FONT,
        fontSize: size,
        fontWeight: 700,
        lineHeight: 1.22,
        letterSpacing: 0.5,
        color: '#FFFFFF',
        whiteSpace: 'pre-line',
        ...a,
      }}
    >
      {text}
    </div>
  );
};

const Bullet: React.FC<{text: string; accent: string; delay: number}> = ({text, accent, delay}) => {
  const a = useEnter(delay);
  return (
    <div style={{display: 'flex', alignItems: 'flex-start', gap: 16, ...a}}>
      <div style={{width: 18, height: 2, background: accent, marginTop: 16, flexShrink: 0}} />
      <div style={{fontFamily: FONT, fontSize: 31, lineHeight: 1.5, color: 'rgba(226,234,246,0.86)'}}>
        {text}
      </div>
    </div>
  );
};

const Bullets: React.FC<{items: string[]; accent: string; delay?: number}> = ({items, accent, delay = 10}) => (
  <div style={{display: 'flex', flexDirection: 'column', gap: 22, marginTop: 40}}>
    {items.map((t, i) => (
      <Bullet key={t} text={t} accent={accent} delay={delay + i * 5} />
    ))}
  </div>
);

/* ---------------------------------------------------------------- 各版式 */
const Statement: React.FC<{s: SlideData; accent: string; dir: string; dirP: string}> = ({s, accent, dir, dirP}) => {
  const isPort = s.orient === 'port';
  return (
    <AbsoluteFill>
      <Backdrop img={s.img} dir={isPort ? dirP : dir} blur={30} dim={0.80} />
      <div style={{position: 'absolute', left: 110, top: 306, width: 940}}>
        <Kicker text={s.kicker} accent={accent} delay={2} />
        <div style={{marginTop: 26}}>
          <Title text={s.title} size={104} delay={6} />
        </div>
      </div>
      <div style={{position: 'absolute', right: 110, top: isPort ? 150 : 300}}>
        <Shot
          img={s.img!}
          dir={isPort ? dirP : dir}
          label={s.label}
          orient={s.orient}
          width={isPort ? 420 : 860}
          delay={14}
          accent={accent}
        />
      </div>
    </AbsoluteFill>
  );
};

const Devices: React.FC<{s: SlideData; accent: string; dir: string; dirP: string}> = ({s, accent, dir, dirP}) => {
  const frames = s.devFrames ?? [];
  return (
    <AbsoluteFill>
      <Backdrop dir={dir} dim={1} />
      <div style={{position: 'absolute', left: 0, right: 0, top: 150, display: 'flex', flexDirection: 'column', alignItems: 'center'}}>
        <Kicker text={s.kicker} accent={accent} delay={2} />
        <div style={{marginTop: 22}}>
          <Title text={s.title} size={84} delay={6} />
        </div>
      </div>
      <div
        style={{
          position: 'absolute',
          left: 0,
          right: 0,
          top: 372,
          height: 560,
          display: 'flex',
          justifyContent: 'center',
          alignItems: 'center',
          gap: 64,
        }}
      >
        {frames.map((f, i) => (
          <Shot
            key={f.label}
            img={f.img}
            dir={f.orient === 'port' ? dirP : dir}
            label={f.label}
            orient={f.orient}
            width={f.orient === 'port' ? 318 : 646}
            delay={12 + i * 6}
            accent={accent}
          />
        ))}
      </div>
      <div style={{position: 'absolute', left: 0, right: 0, bottom: 92, display: 'flex', justifyContent: 'center', gap: 64}}>
        {s.bullets.map((b, i) => (
          <Bullet key={b} text={b} accent={accent} delay={22 + i * 5} />
        ))}
      </div>
    </AbsoluteFill>
  );
};

const Feature: React.FC<{s: SlideData; accent: string; dir: string; dirP: string}> = ({s, accent, dir, dirP}) => {
  const isPort = s.orient === 'port';
  return (
    <AbsoluteFill>
      <Backdrop dir={dir} dim={1} />
      <div style={{position: 'absolute', left: 110, top: 300, width: isPort ? 780 : 660}}>
        <Kicker text={s.kicker} accent={accent} delay={2} />
        <div style={{marginTop: 24}}>
          <Title text={s.title} size={isPort ? 76 : 68} delay={6} />
        </div>
        <Bullets items={s.bullets} accent={accent} delay={14} />
      </div>
      <div style={{position: 'absolute', right: isPort ? 190 : 92, top: isPort ? 128 : 262}}>
        <Shot
          img={s.img!}
          dir={isPort ? dirP : dir}
          label={s.label}
          orient={s.orient}
          width={isPort ? 460 : 912}
          delay={10}
          accent={accent}
        />
      </div>
    </AbsoluteFill>
  );
};

const Brand: React.FC<{s: SlideData; accent: string; dir: string; brand: string}> = ({s, accent, dir, brand}) => {
  const a = useEnter(4);
  const b = useEnter(16);
  const c = useEnter(26);
  return (
    <AbsoluteFill>
      <Backdrop img={s.img} dir={dir} blur={34} dim={0.78} />
      <AbsoluteFill style={{justifyContent: 'center', alignItems: 'center'}}>
        <div style={{...a, display: 'flex', flexDirection: 'column', alignItems: 'center'}}>
          <div
            style={{
              fontFamily: FONT,
              fontSize: 168,
              fontWeight: 700,
              letterSpacing: 22,
              color: '#FFFFFF',
              textShadow: '0 18px 60px rgba(0,0,0,0.55)',
            }}
          >
            {brand}
          </div>
          <div style={{width: 140, height: 4, background: accent, borderRadius: 2, margin: '34px 0 30px', ...b}} />
          <div style={{fontFamily: FONT, fontSize: 54, fontWeight: 500, letterSpacing: 8, color: 'rgba(255,255,255,0.95)', ...b}}>
            {s.kicker}
          </div>
          <div style={{fontFamily: FONT, fontSize: 28, letterSpacing: 3, color: 'rgba(150,180,225,0.9)', marginTop: 26, ...c}}>
            {s.line}
          </div>
        </div>
      </AbsoluteFill>
    </AbsoluteFill>
  );
};

/* ---------------------------------------------------------------- 主组件 */
export const Deck: React.FC<{
  slides: SlideData[];
  accent: string;
  imgDir: string;
  imgPhoneDir: string;
  brand: string;
}> = ({slides, accent, imgDir, imgPhoneDir, brand}) => {
  let cursor = 0;
  const total = slides.length;

  return (
    <AbsoluteFill style={{backgroundColor: '#060A14'}}>
      {slides.map((s, i) => {
        const from = cursor;
        cursor += s.durFrames;
        const Body =
          s.kind === 'statement'
            ? Statement
            : s.kind === 'devices'
            ? Devices
            : s.kind === 'brand'
            ? Brand
            : Feature;
        return (
          <Sequence key={i} from={from} durationInFrames={s.durFrames}>
            <Body s={s} accent={accent} dir={imgDir} dirP={imgPhoneDir} brand={brand} />
            <Chrome index={i} total={total} brand={brand} accent={accent} />
            <Audio src={staticFile(s.audio)} />
          </Sequence>
        );
      })}
    </AbsoluteFill>
  );
};
