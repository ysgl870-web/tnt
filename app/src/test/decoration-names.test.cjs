// Offline: node --test app/src/test/decoration-names.test.cjs (Node >=18)
// Execute the actual WebView expressions, not a second implementation of the matcher.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const read = name => fs.readFileSync(path.join(__dirname, '../main/java/moe/ono/hooks/item/developer', name + '.kt'), 'utf8');
const common = read('TNTDecorationNames');
const extract = (src, name) => src.match(new RegExp('val ' + name + ' = """([\\s\\S]*?)"""\\.trimIndent'))[1];
const helper = extract(common, 'productScript').replace(/\$(PAGE|PLACEHOLDER)/g, (_, key) =>
    common.match(new RegExp('const val ' + key + ' = "([^"]+)"'))[1]);
const scripts = { bubble: extract(read('TNTBubbleLibrary'), 'js'), font: extract(read('TNTFontLibrary'), 'script') };
function render(type, state, { json, cards = [], window = {} } = {}) {
    const src = scripts[type].replace('${TNTDecorationNames.productScript}', () => helper).replace(/\$(?:id|fontId)\b/g, '321');
    const document = {
        title: '今天的人气推荐', body: {innerText: '今天的人气推荐'},
        querySelectorAll(selector) {
            if (!selector.startsWith('script')) return cards;
            if (!selector.includes('script[type="application/json"]')) throw new SyntaxError('Unquoted MIME selector');
            return json ? [{textContent: JSON.stringify(json)}] : [];
        }
    };
    window.__INITIAL_STATE__ = state;
    return JSON.parse(vm.runInNewContext(src, {document, window, performance: {getEntriesByType: () => []}}, {timeout: 1000}));
}
function card(attrs, labels = []) {
    const el = {
        hasAttribute: k => k in attrs, getAttribute: k => attrs[k] ?? null,
        closest: s => s.includes('data-app-id') ? ('data-app-id' in attrs ? el : null) : el,
        querySelectorAll: () => labels.map(([textContent, owner]) => ({textContent, closest: () => owner || el, getAttribute: () => null}))
    };
    return el;
}
for (const [type, appId] of [['bubble', 2], ['font', 5]]) {
    test(`${type}: ignore page title, unscoped name, subtitle, login, placeholder, non-text`, () => {
        const shell = {appId, itemId: 321, title: '今天的人气推荐', name: '今天的人气推荐', subName: '推荐活动', themeName: '推荐主题'};
        for (const itemName of [undefined, '手机统一登录', 'QQ 装扮详情', '字\u200b体详情', '气泡 #321', '字体 321', 'null', {name: '不应出现'}]) {
            assert.ok(!render(type, {...shell, itemName}).name, String(itemName));
        }
    });
    test(`${type}: match exact ID, inherited category and explicit names in embedded JSON`, () => {
        const wrong = appId === 2 ? 5 : 2;
        const state = [{appId: wrong, items: [{itemId: 321, itemName: '错误分类'}]},
            {item_id: '1321', item_name: '推荐产品'}, {id:321, itemName:'缺少分类'},
            {appId, item_id:321, goodsId:322, itemName:'冲突字段'}, {appId, itemId:321, name:'页面标题'}];
        const result = render(type, state, {json:{app_id:appId, items:[{item_id:'321', item_name:'  气泡糖   星河  '}]}});
        assert.equal(result.name, '气泡糖 星河');
        assert.equal(String(result.appId), String(appId));
        assert.equal(result.itemId || result.id, '321');
        assert.equal(render(type, {[type+'Id']:321, [type+'Name']:'云朵糖果'}).name, '云朵糖果');
    });
    test(`${type}: ignore nested recommendations and unrelated cards`, () => {
        const other = card({'data-item-id':'45', 'data-item-name':'错的商品'});
        const cards = [other, card({'data-item-id':'321', 'data-app-id':'8', 'data-item-name':'跨品类'}),
            card({'data-item-id':'321'}, [['推荐商品', other], ['薄荷蛋糕']])];
        assert.equal(render(type, null, {cards}).name, '薄荷蛋糕');
    });
}
test('font: an early image must survive until a later name appears', () => {
    const window = {};
    const image = 'https://example.invalid/preview.png';
    const first = render('font', {appId:5, fontId:321, picUrl:image}, {window});
    assert.equal(first.name, '');
    const next = render('font', {app_id:5, item_id:321, font_name:'点心手写体'}, {window});
    assert.equal(next.name, '点心手写体');
    assert.equal(next.image, image);
});
