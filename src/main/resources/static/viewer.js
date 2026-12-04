import { authReady, authFetch } from '/auth.js?v=lan-http-20261203';

const params=new URLSearchParams(location.search); const code=params.get('code');
const chaptersNode=document.querySelector('#chapters'); const pagesNode=document.querySelector('#page-buttons');
const lightbox=document.querySelector('#lightbox'); const image=document.querySelector('#lightbox-image');
const pageHint=document.querySelector('#page-hint'); let activePages=[]; let activeChapter=''; let activePage=0;
const esc=value=>String(value).replace(/[&<>"']/g,char=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]));
function notice(text,error=false){const node=document.querySelector('#viewer-message');node.textContent=text;node.classList.toggle('error',error);node.hidden=false}
async function load(){
  if(!code){notice('網址缺少漫畫代碼。',true);return}
  try{
    const response=await authFetch(`/api/books/${encodeURIComponent(code)}/metadata`);const data=await response.json();
    if(!response.ok)throw new Error(data.error||'無法讀取書籍 metadata');
    document.title=`${data.title}｜書籍檢視`;
    document.querySelector('#book-title').textContent=data.title;
    document.querySelector('#book-subtitle').textContent=`CODE / ${data.bookCode}　·　${data.chapterCount} 個已解析章節`;
    document.querySelector('#chapter-total').textContent=`${data.chapterCount} 個章節`;
    if(!data.chapters.length){chaptersNode.innerHTML='<div class="empty">尚未找到已解析的章節。請先回到漫畫清單執行「解析」。</div>';return}
    chaptersNode.innerHTML=data.chapters.map((chapter,index)=>`<details class="chapter-card" data-index="${index}"><summary><span class="chapter-name">${chapter.title?esc(chapter.title):`Chapter ${esc(chapter.chapter)}`}</span><span class="chapter-meta">${chapter.pageCount} 頁 <span class="chapter-chevron">⌄</span></span></summary><div class="chapter-detail"><span>Metadata 檔案：${esc(chapter.chapter)}.txt</span>${chapter.sourceCode?`<span>來源章節代碼：${esc(chapter.sourceCode)}</span>`:''}<span>已知圖片頁數：${chapter.pageCount}</span></div></details>`).join('');
    chaptersNode.querySelectorAll('details').forEach((details,index)=>details.addEventListener('toggle',()=>{if(!details.open)return;chaptersNode.querySelectorAll('details').forEach(other=>{if(other!==details)other.open=false});selectChapter(data.chapters[index])}));
    const first=chaptersNode.querySelector('details');if(first)first.open=true;
  }catch(error){notice(error.message,true)}
}
function selectChapter(chapter){activeChapter=chapter.chapter;activePages=chapter.pages;document.querySelector('#pages-heading').textContent=`Chapter ${chapter.chapter} 頁面`;document.querySelector('#page-total').textContent=`${chapter.pageCount} 頁`;pageHint.textContent=chapter.pages.length?'選擇頁碼以開啟圖片預覽。':'這個章節沒有可預覽的圖片。';pagesNode.replaceChildren();chapter.pages.forEach((page,index)=>{const button=document.createElement('button');button.className='page-button';button.type='button';button.textContent=`${page.page} 頁`;button.addEventListener('click',()=>openLightbox(index));pagesNode.append(button)})}
function openLightbox(index){activePage=index;showLightboxPage();lightbox.hidden=false;document.body.classList.add('lightbox-open');document.querySelector('.lightbox-close').focus()}
function showLightboxPage(){const page=activePages[activePage];if(!page)return;image.src=page.imageUrl;image.alt=`Chapter ${activeChapter} 第 ${page.page} 頁`;document.querySelector('#lightbox-caption').textContent=`Chapter ${activeChapter}　·　${page.page} / ${activePages.length}`}
function closeLightbox(){lightbox.hidden=true;image.removeAttribute('src');document.body.classList.remove('lightbox-open')}
function movePage(offset){activePage=(activePage+offset+activePages.length)%activePages.length;showLightboxPage()}
document.querySelector('.lightbox-close').addEventListener('click',closeLightbox);
document.querySelector('.lightbox-prev').addEventListener('click',()=>movePage(-1));
document.querySelector('.lightbox-next').addEventListener('click',()=>movePage(1));
lightbox.addEventListener('click',event=>{if(event.target===lightbox)closeLightbox()});
document.addEventListener('keydown',event=>{if(lightbox.hidden)return;if(event.key==='Escape')closeLightbox();if(event.key==='ArrowLeft')movePage(-1);if(event.key==='ArrowRight')movePage(1)});
authReady.then(load).catch(()=>{});
