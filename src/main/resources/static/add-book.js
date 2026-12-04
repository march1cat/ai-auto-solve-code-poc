import { authReady, authFetch } from '/auth.js?v=lan-http-20261203';

const form=document.querySelector('#add-form'); const errorBox=document.querySelector('#form-error');
authReady.catch(()=>{});
form.addEventListener('submit',async event=>{event.preventDefault();errorBox.hidden=true;const data={code:form.elements.code.value,title:form.elements.title.value,completed:form.elements.completed.checked,is18Limit:form.elements.is18Limit.checked};const button=form.querySelector('button');button.disabled=true;button.textContent='正在加入…';try{const response=await authFetch('/api/books',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(data)});const body=await response.json();if(!response.ok)throw new Error(body.error||'新增失敗');window.location.href='/books.html'}catch(error){errorBox.textContent=error.message;errorBox.hidden=false;button.disabled=false;button.innerHTML='加入清單 <span>→</span>'}});
