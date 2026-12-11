/**
 * SPDX-FileCopyrightText: (c) 2026 Liferay, Inc. https://liferay.com
 * SPDX-License-Identifier: LGPL-2.1-or-later OR LicenseRef-Liferay-DXP-EULA-2.0.0-2023-06
 */

package com.liferay.portal.security.fips.internal.osgi.commands.test;

import com.liferay.arquillian.extension.junit.bridge.junit.Arquillian;
import com.liferay.petra.lang.SafeCloseable;
import com.liferay.petra.string.StringBundler;
import com.liferay.portal.configuration.test.util.ConfigurationTestUtil;
import com.liferay.portal.kernel.json.JSONObject;
import com.liferay.portal.kernel.model.Company;
import com.liferay.portal.kernel.model.PasswordTracker;
import com.liferay.portal.kernel.model.User;
import com.liferay.portal.kernel.security.auth.Authenticator;
import com.liferay.portal.kernel.security.auth.CompanyThreadLocal;
import com.liferay.portal.kernel.security.fips.FIPSModeValidator;
import com.liferay.portal.kernel.security.pwd.PasswordEncryptorUtil;
import com.liferay.portal.kernel.service.PasswordTrackerLocalService;
import com.liferay.portal.kernel.service.UserLocalService;
import com.liferay.portal.kernel.test.ReflectionTestUtil;
import com.liferay.portal.kernel.test.rule.AggregateTestRule;
import com.liferay.portal.kernel.test.rule.DeleteAfterTestRun;
import com.liferay.portal.kernel.test.util.CompanyTestUtil;
import com.liferay.portal.kernel.test.util.PropsValuesTestUtil;
import com.liferay.portal.kernel.test.util.RandomTestUtil;
import com.liferay.portal.kernel.test.util.TestPropsValues;
import com.liferay.portal.kernel.test.util.UserTestUtil;
import com.liferay.portal.kernel.util.HashMapDictionaryBuilder;
import com.liferay.portal.kernel.util.PropsKeys;
import com.liferay.portal.kernel.util.StringUtil;
import com.liferay.portal.security.fips.test.util.FIPSTestUtil;
import com.liferay.portal.test.rule.Inject;
import com.liferay.portal.test.rule.LiferayIntegrationTestRule;

import java.util.Collections;
import java.util.Date;
import java.util.List;

import org.junit.After;
import org.junit.Assert;
import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * @author Jorge García Jiménez
 */
@RunWith(Arquillian.class)
public class FIPSOSGiCommandsTest {

	@ClassRule
	@Rule
	public static final AggregateTestRule aggregateTestRule =
		new LiferayIntegrationTestRule();

	@After
	public void tearDown() throws Exception {
		ConfigurationTestUtil.deleteConfiguration(
			_KEY_MANAGER_CONFIGURATION_PID);
	}

	@Test
	public void testCheck() throws Exception {
		try (SafeCloseable safeCloseable1 =
				PropsValuesTestUtil.swapWithSafeCloseable(
					"COMPANY_ENCRYPTION_ALGORITHM", "AES", false);
			SafeCloseable safeCloseable2 =
				PropsValuesTestUtil.swapWithSafeCloseable(
					"DEFAULT_ADMIN_PASSWORD", RandomTestUtil.randomString(14));
			SafeCloseable safeCloseable3 =
				PropsValuesTestUtil.swapWithSafeCloseable(
					"PASSWORDS_DEFAULT_POLICY_MIN_LENGTH", 14);
			SafeCloseable safeCloseable4 =
				PropsValuesTestUtil.swapWithSafeCloseable(
					"PASSWORDS_ENCRYPTION_ALGORITHM",
					"PBKDF2WithHmacSHA256/256/1300000", false);
			SafeCloseable safeCloseable5 =
				PropsValuesTestUtil.swapWithSafeCloseable(
					"TUNNEL_UTIL_VERIFY_SSL_HOSTNAME", "true", false);
			SafeCloseable safeCloseable6 =
				PropsValuesTestUtil.swapWithSafeCloseable(
					"TUNNELING_SERVLET_ENCRYPTION_ALGORITHM", "AES")) {

			Assert.assertEquals(
				"No FIPS boot blockers were found\nThe JVM's security " +
					"providers, SecureRandom provider, and TLS and " +
						"certificate revocation properties are checked only " +
							"when FIPS mode boots",
				_check());
		}

		try (SafeCloseable safeCloseable =
				PropsValuesTestUtil.swapWithSafeCloseable(
					"PASSWORDS_DEFAULT_POLICY_MIN_LENGTH", 13)) {

			String message = _check();

			Assert.assertTrue(
				message,
				message.startsWith(
					"The following FIPS boot blockers were found:"));
			Assert.assertFalse(message, message.contains("Key Encryption Key"));
			Assert.assertTrue(
				message,
				message.contains(
					StringBundler.concat(
						"Passwords: FIPS mode requires the property \"",
						PropsKeys.PASSWORDS_DEFAULT_POLICY_MIN_LENGTH,
						"\" to be at least 14")));
			Assert.assertTrue(
				message,
				message.endsWith(
					"The JVM's security providers, SecureRandom provider, " +
						"and TLS and certificate revocation properties are " +
							"checked only when FIPS mode boots"));
		}

		ConfigurationTestUtil.saveConfiguration(
			_KEY_MANAGER_CONFIGURATION_PID,
			HashMapDictionaryBuilder.<String, Object>put(
				"companyKEKIdentifier", RandomTestUtil.randomString()
			).build());

		String message = _check();

		Assert.assertTrue(
			message,
			message.contains(
				StringBundler.concat(
					"Key Encryption Key: Unable to reach the key encryption ",
					"key for company ", TestPropsValues.getCompanyId(), ": ")));
	}

	@Test
	public void testHashPlaintextPasswords() throws Exception {
		try (AutoCloseable autoCloseable =
				ReflectionTestUtil.setFieldValueWithAutoCloseable(
					PasswordEncryptorUtil.class,
					"_PASSWORDS_ENCRYPTION_ALGORITHM",
					"PBKDF2WITHHMACSHA256/256/1300000")) {

			_company = CompanyTestUtil.addCompany();

			try (SafeCloseable safeCloseable = CompanyThreadLocal.lock(
					_company.getCompanyId())) {

				_testHashPlaintextPasswords();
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

	private User _addUser(String password, boolean passwordEncrypted)
		throws Exception {

		User user = UserTestUtil.addUser(_company);

		user.setPassword(password);
		user.setPasswordEncrypted(passwordEncrypted);

		return _userLocalService.updateUser(user);
	}

	private void _assertPassword(String password, User user) throws Exception {
		user = _userLocalService.getUser(user.getUserId());

		Assert.assertTrue(user.isPasswordEncrypted());
		Assert.assertFalse(StringUtil.startsWith(user.getPassword(), "{NONE}"));

		Assert.assertEquals(
			Authenticator.SUCCESS,
			_userLocalService.authenticateByUserId(
				user.getCompanyId(), user.getUserId(), password,
				Collections.emptyMap(), Collections.emptyMap(), null));
	}

	private String _check() {
		return ReflectionTestUtil.invoke(
			_fipsOSGiCommands, "check", new Class<?>[0]);
	}

	private String _hashPlaintextPasswords() {
		return ReflectionTestUtil.invoke(
			_fipsOSGiCommands, "hashPlaintextPasswords", new Class<?>[0]);
	}

	private String _hashPlaintextPasswords(int minutes) {
		return ReflectionTestUtil.invoke(
			_fipsOSGiCommands, "hashPlaintextPasswords",
			new Class<?>[] {int.class}, minutes);
	}

	private void _testHashPlaintextPasswords() throws Exception {
		String password1 = RandomTestUtil.randomString(
			FIPSModeValidator.PASSWORDS_MIN_LENGTH);

		User user1 = _addUser(password1, false);

		String password2 = RandomTestUtil.randomString(
			FIPSModeValidator.PASSWORDS_MIN_LENGTH);

		User user2 = _addUser("{NONE}" + password2, true);

		String password3 = RandomTestUtil.randomString(
			FIPSModeValidator.PASSWORDS_MIN_LENGTH - 1);

		User user3 = _addUser(password3, false);

		PasswordTracker passwordTracker = _addPasswordTracker(
			"{NONE}" + RandomTestUtil.randomString(), user1);

		try (SafeCloseable safeCloseable =
				PropsValuesTestUtil.swapWithSafeCloseable(
					"PASSWORDS_ENCRYPTION_ALGORITHM", "NONE", false)) {

			Assert.assertEquals(
				"Algorithm \"NONE\" is not allowed in FIPS mode",
				_hashPlaintextPasswords());
		}

		Assert.assertNotNull(
			_passwordTrackerLocalService.fetchPasswordTracker(
				passwordTracker.getPasswordTrackerId()));

		try (SafeCloseable safeCloseable =
				PropsValuesTestUtil.swapWithSafeCloseable(
					"PASSWORDS_ENCRYPTION_ALGORITHM",
					"PBKDF2WithHmacSHA256/256/1300000", false)) {

			Assert.assertEquals(
				StringBundler.concat(
					"Company ", _company.getCompanyId(),
					": 3 plaintext passwords left"),
				_hashPlaintextPasswords(0));
			Assert.assertEquals(
				StringBundler.concat(
					"Company ", _company.getCompanyId(),
					": 0 plaintext passwords left"),
				_hashPlaintextPasswords());
		}

		Assert.assertNull(
			_passwordTrackerLocalService.fetchPasswordTracker(
				passwordTracker.getPasswordTrackerId()));

		_assertPassword(password1, user1);
		_assertPassword(password2, user2);
		_assertPassword(password3, user3);

		List<JSONObject> jsonObjects =
			FIPSTestUtil.getAuditLogFieldsJSONObjects(
				_company.getCompanyId(), "plaintext-passwords-hashed");

		Assert.assertEquals(jsonObjects.toString(), 2, jsonObjects.size());

		JSONObject jsonObject = jsonObjects.get(0);

		Assert.assertEquals(
			1, jsonObject.getLong("deleted-password-trackers-count"));
		Assert.assertEquals(0, jsonObject.getLong("hashed-passwords-count"));

		jsonObject = jsonObjects.get(1);

		Assert.assertEquals(
			0, jsonObject.getLong("deleted-password-trackers-count"));
		Assert.assertEquals(3, jsonObject.getLong("hashed-passwords-count"));
		Assert.assertEquals(0, jsonObject.getLong("replaced-passwords-count"));
	}

	private static final String _KEY_MANAGER_CONFIGURATION_PID =
		"com.liferay.portal.security.key.internal.profile.configuration." +
			"KeyManagerConfiguration";

	@DeleteAfterTestRun
	private Company _company;

	@Inject(
		filter = "component.name=com.liferay.portal.security.fips.internal.osgi.commands.FIPSOSGiCommands",
		type = Inject.NoType.class
	)
	private Object _fipsOSGiCommands;

	@Inject
	private PasswordTrackerLocalService _passwordTrackerLocalService;

	@Inject
	private UserLocalService _userLocalService;

}