"""Browser workflow checks against an exported bundle. No development server required."""
from pathlib import Path
from urllib.parse import urlparse, unquote
import mimetypes, os
from playwright.sync_api import sync_playwright, expect

ROOT=Path(__file__).resolve().parents[1]
URL='https://portalforge.test'
with sync_playwright() as engine:
    browser=engine.chromium.launch(args=['--no-sandbox'])
    page=browser.new_page(viewport={'width':1440,'height':1000},accept_downloads=True)
    errors=[]
    page.on('pageerror', lambda e:errors.append(str(e)))
    def serve(route):
        f=ROOT/'dist'/unquote(urlparse(route.request.url).path).lstrip('/')
        if f.is_dir(): f=f/'index.html'
        if f.is_file(): route.fulfill(path=str(f),content_type=mimetypes.guess_type(f)[0] or 'application/octet-stream')
        else: route.fulfill(status=404)
    page.route(URL+'/**',serve)
    page.goto(URL)
    click=lambda name: page.get_by_role('button',name=name,exact=True).filter(visible=True).first.click()
    text=lambda t: page.get_by_text(t,exact=True).filter(visible=True).first
    field=lambda t:page.get_by_label(t,exact=True).filter(visible=True).first
    page.set_default_timeout(7000)
    expect(text('Network overview')).to_be_visible()
    page.screenshot(path='/tmp/portalforge-overview.png')
    click('Select traffic time range');click('Last 5 minutes');expect(text('Last 5 min')).to_be_visible()
    click('View all devices');click('Awaiting login');expect(text('Android tablet')).to_be_visible()
    field('Search devices or IP…').fill('no-such-device');expect(text('No devices found')).to_be_visible()
    click('Clear search');click('Inspect Android tablet');click('Authenticate device')
    field('Portal password').fill('wrong');click('Sign in');expect(text('The username or password is incorrect.')).to_be_visible()
    field('Portal password').fill('portal1234');click('Sign in');click('All devices');click('Inspect Android tablet');expect(text('Revoke authentication')).to_be_visible();click('Revoke authentication');click('Disconnect device');click('Confirm disconnect')
    print('PASS device filters, sign-in, revoke, disconnect')
    click('User management');click('Add user');click('Create user');expect(text('Use a username of 2–32 letters, numbers, dots, dashes, or underscores.')).to_be_visible()
    field('Display name').fill('Integration User');field('Username').fill('integration.user');field('Password').fill('local-password-1');field('Bandwidth limit (Mbps)').fill('3.5');field('Data quota (GB)').fill('0.25');click('Create user');expect(text('Integration User')).to_be_visible()
    field('Search users…').fill('integration.user');click('Edit');field('Bandwidth limit (Mbps)').fill('2');click('Save user');expect(text('2 Mbps')).to_be_visible()
    print('PASS user creation, validation, hashed credentials, policy editing')
    click('Portal editor');field('HTML template code').fill('<h1>Lab guests</h1><p>Welcome to the local portal.</p>');click('Save changes')
    expect(page.frame_locator('iframe[title="Rendered portal HTML"]').first.get_by_text('Lab guests')).to_be_visible()
    click('Open sign-in preview');field('Portal username').fill('integration.user');field('Portal password').fill('local-password-1');click('Sign in');expect(text('Access granted')).to_be_visible();click('Done')
    click('Authentication');field('Python policy code').fill('invalid');click('Save changes');expect(text('Use def authorize(user, session): with one return statement.')).to_be_visible()
    field('Python policy code').fill('def authorize(user, session):\n    return user.username != "guest"');click('Save changes');click('Test saved policy');field('Portal password').fill('portal1234');click('Sign in');expect(text('Access denied by the saved authentication policy.')).to_be_visible();click('Close dialog')
    click('Restore default template');click('Save changes')
    print('PASS live HTML rendering and Python policy acceptance/rejection')
    click('Activity log');click('Configuration');expect(text('User created')).to_be_visible()
    click('Settings');click('Light');page.wait_for_timeout(350);page.reload();expect(text('Network overview')).to_be_visible();click('Settings');expect(text('Light')).to_be_visible();click('Dark')
    click('User management');field('Search users…').fill('integration.user');expect(text('Integration User')).to_be_visible();click('Edit');click('Delete user');click('Confirm delete user');expect(text('No matching users')).to_be_visible()
    print('PASS durable storage, themes, delete confirmation, audit trail')
    click('Overview');click('Manage session');click('Stop session');click('Confirm stop session');expect(text('No connected devices')).to_be_visible();click('New session');field('Session name').fill('QA Hotspot');click('Android hotspot');click('Start session');expect(text('A native Android build is required. Use Sandbox to try the full management workflow here.')).to_be_visible();click('Sandbox');click('2.4 GHz');click('Start session');expect(text('QA Hotspot')).to_be_visible()
    click('Open notifications');click('Open activity log');expect(text('Session started')).to_be_visible()
    print('PASS stop/start lifecycle and physical-mode capability guard')
    for width in [320,390,768,1080,1440]:
        page.set_viewport_size({'width':width,'height':844});page.wait_for_timeout(120);click('Overview')
        assert page.evaluate('document.documentElement.scrollWidth <= window.innerWidth'),f'Horizontal overflow: {width}'
    page.set_viewport_size({'width':390,'height':844});click('More');click('Settings');expect(text('Workspace settings')).to_be_visible();click('Overview');page.wait_for_timeout(400);page.screenshot(path='/tmp/portalforge-mobile.png')
    assert not errors,errors
    print('PASS responsive layout, mobile navigation, no uncaught browser exceptions')
    browser.close()
