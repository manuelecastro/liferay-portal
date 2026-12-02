/**
 * SPDX-FileCopyrightText: (c) 2026 Liferay, Inc. https://liferay.com
 * SPDX-License-Identifier: LGPL-2.1-or-later OR LicenseRef-Liferay-DXP-EULA-2.0.0-2023-06
 */

package com.liferay.portal.security.fips.internal.instance.lifecycle.test;

import com.liferay.arquillian.extension.junit.bridge.junit.Arquillian;
import com.liferay.expando.kernel.model.ExpandoColumn;
import com.liferay.expando.kernel.service.ExpandoColumnLocalService;
import com.liferay.expando.kernel.service.ExpandoTableLocalService;
import com.liferay.petra.lang.SafeCloseable;
import com.liferay.portal.instance.lifecycle.PortalInstanceLifecycleListener;
import com.liferay.portal.kernel.json.JSONObject;
import com.liferay.portal.kernel.model.Company;
import com.liferay.portal.kernel.model.PasswordTracker;
import com.liferay.portal.kernel.model.RememberMeToken;
import com.liferay.portal.kernel.model.Ticket;
import com.liferay.portal.kernel.model.TicketConstants;
import com.liferay.portal.kernel.model.User;
import com.liferay.portal.kernel.security.auth.Authenticator;
import com.liferay.portal.kernel.security.fips.FIPSModeValidator;
import com.liferay.portal.kernel.security.pwd.PasswordEncryptorUtil;
import com.liferay.portal.kernel.service.PasswordTrackerLocalService;
import com.liferay.portal.kernel.service.RememberMeTokenLocalService;
import com.liferay.portal.kernel.service.ServiceContext;
import com.liferay.portal.kernel.service.TicketLocalService;
import com.liferay.portal.kernel.service.UserLocalService;
import com.liferay.portal.kernel.test.ReflectionTestUtil;
import com.liferay.portal.kernel.test.rule.AggregateTestRule;
import com.liferay.portal.kernel.test.rule.DeleteAfterTestRun;
import com.liferay.portal.kernel.test.util.CompanyTestUtil;
import com.liferay.portal.kernel.test.util.PropsValuesTestUtil;
import com.liferay.portal.kernel.test.util.RandomTestUtil;
import com.liferay.portal.kernel.test.util.UserTestUtil;
import com.liferay.portal.kernel.util.StringUtil;
import com.liferay.portal.kernel.util.Time;
import com.liferay.portal.security.fips.test.util.FIPSTestUtil;
import com.liferay.portal.test.rule.Inject;
import com.liferay.portal.test.rule.LiferayIntegrationTestRule;

import java.util.Collections;
import java.util.Date;
import java.util.List;

import org.junit.Assert;
import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * @author Manuele Castro
 */
@RunWith(Arquillian.class)
public class FIPSCleanUpPortalInstanceLifecycleListenerTest {

	@ClassRule
	@Rule
	public static final AggregateTestRule aggregateTestRule =
		new LiferayIntegrationTestRule();

	@Test
	public void testPortalInstanceRegistered() throws Exception {

		// Hash with an algorithm that FIPS mode allows, from the company's own
		// users on, because test portals hash with NONE

		try (AutoCloseable autoCloseable =
				ReflectionTestUtil.setFieldValueWithAutoCloseable(
					PasswordEncryptorUtil.class,
					"_PASSWORDS_ENCRYPTION_ALGORITHM",
					"PBKDF2WITHHMACSHA256/256/1300000")) {

			_company = CompanyTestUtil.addCompany();

			try (SafeCloseable safeCloseable =
					PropsValuesTestUtil.swapWithSafeCloseable(
						"FIPS_ENABLED", true)) {

				_testPortalInstanceRegistered();
			}
		}
	}

	private PasswordTracker _addPasswordTracker(String password, User user) {
		PasswordTracker passwordTracker =
			_passwordTrackerLocalService.createPasswordTracker(
				RandomTestUtil.nextLong());

		passwordTracker.setCompanyId(user.getCompanyId());
		passwordTracker.setUserId(user.getUserId());
		passwordTracker.setCreateDate(new Date());
		passwordTracker.setPassword(password);

		return _passwordTrackerLocalService.addPasswordTracker(passwordTracker);
	}

	private RememberMeToken _addRememberMeToken(User user) throws Exception {
		return _rememberMeTokenLocalService.addRememberMeToken(
			_company.getCompanyId(), user.getUserId(),
			new Date(System.currentTimeMillis() + Time.DAY),
			value -> {
			});
	}

	private Ticket _addTicket(int type, User user) {
		return _ticketLocalService.addTicket(
			_company.getCompanyId(), User.class.getName(), user.getUserId(),
			type, user.getEmailAddress(), null,
			new Date(System.currentTimeMillis() + Time.DAY),
			new ServiceContext());
	}

	private User _addUser(String password, boolean passwordEncrypted)
		throws Exception {

		User user = UserTestUtil.addUser(_company);

		user.setPassword(password);
		user.setPasswordEncrypted(passwordEncrypted);

		return _userLocalService.updateUser(user);
	}

	private void _assertPassword(int authResult, String password, User user)
		throws Exception {

		user = _userLocalService.getUser(user.getUserId());

		Assert.assertTrue(user.isPasswordEncrypted());
		Assert.assertFalse(StringUtil.startsWith(user.getPassword(), "{NONE}"));

		Assert.assertEquals(
			authResult,
			_userLocalService.authenticateByUserId(
				user.getCompanyId(), user.getUserId(), password,
				Collections.emptyMap(), Collections.emptyMap(), null));
	}

	private void _portalInstanceRegistered() throws Exception {
		PortalInstanceLifecycleListener portalInstanceLifecycleListener =
			FIPSTestUtil.createFIPSCleanUpPortalInstanceLifecycleListener();

		ReflectionTestUtil.setFieldValue(
			portalInstanceLifecycleListener, "_expandoColumnLocalService",
			_expandoColumnLocalService);
		ReflectionTestUtil.setFieldValue(
			portalInstanceLifecycleListener, "_expandoTableLocalService",
			_expandoTableLocalService);
		ReflectionTestUtil.setFieldValue(
			portalInstanceLifecycleListener, "_passwordTrackerLocalService",
			_passwordTrackerLocalService);
		ReflectionTestUtil.setFieldValue(
			portalInstanceLifecycleListener, "_rememberMeTokenLocalService",
			_rememberMeTokenLocalService);
		ReflectionTestUtil.setFieldValue(
			portalInstanceLifecycleListener, "_ticketLocalService",
			_ticketLocalService);
		ReflectionTestUtil.setFieldValue(
			portalInstanceLifecycleListener, "_userLocalService",
			_userLocalService);

		portalInstanceLifecycleListener.portalInstanceRegistered(_company);
	}

	private void _testPortalInstanceRegistered() throws Exception {

		// In FIPS mode, registering the company already cleaned it up

		ExpandoColumn expandoColumn =
			_expandoColumnLocalService.getDefaultTableColumn(
				_company.getCompanyId(), Company.class.getName(),
				"fipsSignInTokensDeleted");

		if (expandoColumn != null) {
			_expandoColumnLocalService.deleteColumn(expandoColumn);
		}

		User guestUser = _userLocalService.getGuestUser(
			_company.getCompanyId());

		String password1 = RandomTestUtil.randomString(
			FIPSModeValidator.PASSWORDS_MIN_LENGTH);

		User user1 = _addUser(password1, false);

		String password2 = RandomTestUtil.randomString(
			FIPSModeValidator.PASSWORDS_MIN_LENGTH);

		User user2 = _addUser("{NONE}" + password2, true);

		String password3 = RandomTestUtil.randomString(
			FIPSModeValidator.PASSWORDS_MIN_LENGTH - 1);

		User user3 = _addUser(password3, false);

		PasswordTracker passwordTracker1 = _addPasswordTracker(
			"{NONE}" + RandomTestUtil.randomString(), user1);
		PasswordTracker passwordTracker2 = _addPasswordTracker(
			PasswordEncryptorUtil.encrypt(
				RandomTestUtil.randomString(
					FIPSModeValidator.PASSWORDS_MIN_LENGTH)),
			user1);

		RememberMeToken rememberMeToken = _addRememberMeToken(user1);

		Ticket emailAddressTicket = _addTicket(
			TicketConstants.TYPE_EMAIL_ADDRESS, user1);
		Ticket impersonateTicket = _addTicket(
			TicketConstants.TYPE_IMPERSONATE, user1);
		Ticket onDemandAdminLoginTicket = _addTicket(
			TicketConstants.TYPE_ON_DEMAND_ADMIN_LOGIN, user1);
		Ticket onDemandUserLoginTicket = _addTicket(
			TicketConstants.TYPE_ON_DEMAND_USER_LOGIN, user1);
		Ticket passwordTicket = _addTicket(
			TicketConstants.TYPE_PASSWORD, user1);

		_portalInstanceRegistered();

		_assertPassword(Authenticator.SUCCESS, password1, user1);
		_assertPassword(Authenticator.SUCCESS, password2, user2);
		_assertPassword(Authenticator.FAILURE, password3, user3);

		User updatedGuestUser = _userLocalService.getUser(
			guestUser.getUserId());

		Assert.assertEquals(
			guestUser.getPassword(), updatedGuestUser.getPassword());
		Assert.assertFalse(updatedGuestUser.isPasswordEncrypted());

		Assert.assertNull(
			_passwordTrackerLocalService.fetchPasswordTracker(
				passwordTracker1.getPasswordTrackerId()));
		Assert.assertNotNull(
			_passwordTrackerLocalService.fetchPasswordTracker(
				passwordTracker2.getPasswordTrackerId()));

		Assert.assertNull(
			_rememberMeTokenLocalService.fetchRememberMeToken(
				rememberMeToken.getRememberMeTokenId()));

		Assert.assertNotNull(
			_ticketLocalService.fetchTicket(emailAddressTicket.getTicketId()));
		Assert.assertNull(
			_ticketLocalService.fetchTicket(impersonateTicket.getTicketId()));
		Assert.assertNull(
			_ticketLocalService.fetchTicket(
				onDemandAdminLoginTicket.getTicketId()));
		Assert.assertNull(
			_ticketLocalService.fetchTicket(
				onDemandUserLoginTicket.getTicketId()));
		Assert.assertNull(
			_ticketLocalService.fetchTicket(passwordTicket.getTicketId()));

		List<JSONObject> jsonObjects =
			FIPSTestUtil.getAuditLogFieldsJSONObjects(
				_company.getCompanyId(), "plaintext-passwords-hashed");

		Assert.assertEquals(jsonObjects.toString(), 1, jsonObjects.size());

		JSONObject jsonObject = jsonObjects.get(0);

		Assert.assertEquals(
			1, jsonObject.getLong("deleted-password-trackers-count"));
		Assert.assertEquals(2, jsonObject.getLong("hashed-passwords-count"));
		Assert.assertEquals(1, jsonObject.getLong("replaced-passwords-count"));

		jsonObjects = FIPSTestUtil.getAuditLogFieldsJSONObjects(
			_company.getCompanyId(), "sign-in-tokens-deleted");

		Assert.assertEquals(jsonObjects.toString(), 1, jsonObjects.size());

		jsonObject = jsonObjects.get(0);

		Assert.assertEquals(
			1, jsonObject.getLong("deleted-remember-me-tokens-count"));
		Assert.assertEquals(4, jsonObject.getLong("deleted-tickets-count"));

		rememberMeToken = _addRememberMeToken(user1);
		passwordTicket = _addTicket(TicketConstants.TYPE_PASSWORD, user1);

		_portalInstanceRegistered();

		Assert.assertNotNull(
			_rememberMeTokenLocalService.fetchRememberMeToken(
				rememberMeToken.getRememberMeTokenId()));
		Assert.assertNotNull(
			_ticketLocalService.fetchTicket(passwordTicket.getTicketId()));

		jsonObjects = FIPSTestUtil.getAuditLogFieldsJSONObjects(
			_company.getCompanyId(), "plaintext-passwords-hashed");

		Assert.assertEquals(jsonObjects.toString(), 1, jsonObjects.size());

		jsonObjects = FIPSTestUtil.getAuditLogFieldsJSONObjects(
			_company.getCompanyId(), "sign-in-tokens-deleted");

		Assert.assertEquals(jsonObjects.toString(), 1, jsonObjects.size());
	}

	@DeleteAfterTestRun
	private Company _company;

	@Inject
	private ExpandoColumnLocalService _expandoColumnLocalService;

	@Inject
	private ExpandoTableLocalService _expandoTableLocalService;

	@Inject
	private PasswordTrackerLocalService _passwordTrackerLocalService;

	@Inject
	private RememberMeTokenLocalService _rememberMeTokenLocalService;

	@Inject
	private TicketLocalService _ticketLocalService;

	@Inject
	private UserLocalService _userLocalService;

}